package be.imgn.mimir.storage;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.lang.foreign.MemorySegment;
import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;

/**
 * A B+tree mapping unique byte-string keys, ordered as unsigned bytes, to {@code long} values.
 *
 * <p>The root page never moves and identifies the tree. Readers and non-splitting writers descend with latch coupling,
 * shared on inner nodes; an insert that finds its leaf full restarts and descends with exclusive latches, keeping only
 * the ancestors that may have to split. Nodes are not merged when they empty.
 */
public final class BTree {

    /** The largest key the tree accepts, chosen so that a node always holds several cells. */
    public static final int MAX_KEY_SIZE = 2000;

    /** Returned by {@link #get(MemorySegment)} when the key is absent. */
    public static final long NOT_FOUND = -1L;

    private static final int MAX_CELL_SIZE = MAX_KEY_SIZE + Node.VALUE_SIZE;
    private static final MemorySegment EMPTY_KEY = MemorySegment.ofArray(new byte[0]);

    private final BufferPool pool;
    private final long root;

    private BTree(BufferPool pool, long root) {
        this.pool = pool;
        this.root = root;
    }

    /**
     * Creates an empty tree.
     *
     * @param pool the buffer pool to allocate pages from
     * @return the new tree
     */
    public static BTree create(BufferPool pool) {
        Frame frame = pool.allocate();
        frame.lockExclusive();
        try {
            Page.init(frame.data(), Page.TYPE_LEAF);
            frame.markDirty();
            return new BTree(pool, frame.pageId());
        } finally {
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    /**
     * Opens an existing tree.
     *
     * @param pool the buffer pool holding the tree's pages
     * @param root the root page, as returned by {@link #rootPage()}
     * @return the tree
     * @throws MimirException if {@code root} is not a B+tree page
     */
    public static BTree open(BufferPool pool, long root) {
        Frame frame = pool.pin(root);
        frame.lockShared();
        byte type = Page.type(frame.data());
        frame.unlockShared();
        frame.unpin();
        if (type != Page.TYPE_LEAF && type != Page.TYPE_INNER) {
            throw new MimirException(SqlState.DATA_CORRUPTED, "page " + root + " is not a B+tree page");
        }
        return new BTree(pool, root);
    }

    /**
     * Returns the page that identifies this tree.
     *
     * @return the root page id
     */
    public long rootPage() {
        return root;
    }

    /**
     * Inserts a key.
     *
     * @param key the key, at most {@link #MAX_KEY_SIZE} bytes
     * @param value the value to associate with the key
     * @return {@code false} if the key is already present, in which case nothing changes
     * @throws MimirException if the key is too long
     */
    public boolean insert(MemorySegment key, long value) {
        return insert(key, value, null);
    }

    /**
     * Adds a key and journals a note with the change.
     *
     * @param key the key
     * @param value the value to map it to
     * @param note the note to journal with the insertion, or null
     * @return {@code false} if the key is already present, in which case nothing changes
     * @throws MimirException if the key is too long
     */
    public boolean insert(MemorySegment key, long value, byte @Nullable [] note) {
        if (key.byteSize() > MAX_KEY_SIZE) {
            throw new MimirException(
                    SqlState.PROGRAM_LIMIT_EXCEEDED,
                    "index key of " + key.byteSize() + " bytes exceeds the maximum of " + MAX_KEY_SIZE);
        }
        Frame leaf = findLeaf(key, true);
        try {
            int result = Node.search(leaf.data(), key);
            if (result >= 0) {
                return false;
            }
            if (Node.insertAt(leaf.data(), Node.position(result), key, value)) {
                leaf.markDirty();
                leaf.note(note);
                return true;
            }
        } finally {
            leaf.unlockExclusive();
            leaf.unpin();
        }
        return insertWithSplits(key, value, note);
    }

    /**
     * Looks a key up.
     *
     * @param key the key
     * @return the value of the key, or {@link #NOT_FOUND}
     */
    public long get(MemorySegment key) {
        Frame leaf = findLeaf(key, false);
        try {
            int slot = Node.search(leaf.data(), key);
            return slot >= 0 ? Node.value(leaf.data(), slot) : NOT_FOUND;
        } finally {
            leaf.unlockShared();
            leaf.unpin();
        }
    }

    /**
     * Removes a key.
     *
     * @param key the key
     * @return {@code false} if the key was absent
     */
    public boolean delete(MemorySegment key) {
        return delete(key, null);
    }

    /**
     * Removes a key and journals a note with the change.
     *
     * @param key the key
     * @param note the note to journal with the removal, or null
     * @return {@code false} if the key was not present
     */
    public boolean delete(MemorySegment key, byte @Nullable [] note) {
        Frame leaf = findLeaf(key, true);
        try {
            int slot = Node.search(leaf.data(), key);
            if (slot < 0) {
                return false;
            }
            Page.removeAt(leaf.data(), slot);
            leaf.markDirty();
            leaf.note(note);
            return true;
        } finally {
            leaf.unlockExclusive();
            leaf.unpin();
        }
    }

    /**
     * Starts an ascending scan.
     *
     * @param from the smallest key to return, or {@code null} to start at the first key
     * @return a cursor positioned before the first key greater than or equal to {@code from}
     */
    public BTreeCursor seek(@Nullable MemorySegment from) {
        return seek(from, null);
    }

    /**
     * Starts an ascending scan that the caller will end at a bound. Knowing the bound lets a scan of a few keys copy
     * those keys instead of a whole leaf; the caller still has to test each key against it.
     *
     * @param from the smallest key to return, or {@code null} to start at the first key
     * @param stop the bound, or {@code null} for none: the caller reads no key that sorts after every key starting with
     *     these bytes
     * @return a cursor positioned before the first key greater than or equal to {@code from}
     */
    public BTreeCursor seek(@Nullable MemorySegment from, @Nullable MemorySegment stop) {
        MemorySegment start = from == null ? EMPTY_KEY : from;
        Frame leaf = findLeaf(start, false);
        try {
            return new BTreeCursor(pool, leaf.data(), start, stop);
        } finally {
            leaf.unlockShared();
            leaf.unpin();
        }
    }

    /** Returns the leaf that holds or would hold a key, pinned and latched. */
    private Frame findLeaf(MemorySegment key, boolean exclusive) {
        while (true) {
            Frame frame = pool.pin(root);
            frame.lockShared();
            if (Page.type(frame.data()) != Page.TYPE_LEAF) {
                return descend(frame, key, exclusive);
            }
            if (!exclusive) {
                return frame;
            }
            frame.unlockShared();
            frame.lockExclusive();
            if (Page.type(frame.data()) == Page.TYPE_LEAF) {
                return frame;
            }
            frame.unlockExclusive();
            frame.unpin();
        }
    }

    private Frame descend(Frame inner, MemorySegment key, boolean exclusive) {
        Frame parent = inner;
        while (true) {
            boolean leafBelow = Page.level(parent.data()) == 1;
            Frame child;
            try {
                child = pool.pin(Node.childFor(parent.data(), key));
            } catch (MimirException e) {
                parent.unlockShared();
                parent.unpin();
                throw e;
            }
            if (leafBelow && exclusive) {
                child.lockExclusive();
            } else {
                child.lockShared();
            }
            parent.unlockShared();
            parent.unpin();
            if (leafBelow) {
                return child;
            }
            parent = child;
        }
    }

    private boolean insertWithSplits(MemorySegment key, long value, byte @Nullable [] note) {
        ArrayDeque<Frame> path = new ArrayDeque<>();
        ChangeGroup group = new ChangeGroup(pool);
        boolean done = false;
        try {
            Frame frame = lockExclusive(root, path);
            while (Page.type(frame.data()) != Page.TYPE_LEAF) {
                long child = Node.childFor(frame.data(), key);
                frame = lockExclusive(child, path);
            }
            if (Node.search(frame.data(), key) >= 0) {
                return false;
            }
            path.forEach(group::add);
            propagate(path, group, key, value);
            done = true;
            return true;
        } finally {
            if (group.isEmpty()) {
                release(path);
            } else if (done) {
                group.commit(note);
            } else {
                group.abort();
            }
        }
    }

    /** Latches a node exclusively and pushes it, dropping its ancestors if it cannot split. */
    private Frame lockExclusive(long pageId, ArrayDeque<Frame> path) {
        Frame frame = pool.pin(pageId);
        frame.lockExclusive();
        if (Page.freeSpace(frame.data()) >= MAX_CELL_SIZE) {
            release(path);
        }
        path.addLast(frame);
        return frame;
    }

    private static void release(ArrayDeque<Frame> path) {
        Frame frame = path.pollLast();
        while (frame != null) {
            frame.unlockExclusive();
            frame.unpin();
            frame = path.pollLast();
        }
    }

    /** Inserts a cell into the last node of the path, splitting upwards as far as needed. */
    private void propagate(ArrayDeque<Frame> path, ChangeGroup group, MemorySegment key, long value) {
        MemorySegment pendingKey = key;
        long pendingValue = value;
        while (true) {
            Frame frame = path.getLast();
            MemorySegment page = frame.data();
            frame.markDirty();
            if (Node.insertAt(page, Node.position(Node.search(page, pendingKey)), pendingKey, pendingValue)) {
                return;
            }
            if (path.size() == 1) {
                splitRoot(frame, group, pendingKey, pendingValue);
                return;
            }
            Split split = split(frame, group, pendingKey, pendingValue);
            pendingKey = split.separator();
            pendingValue = split.right();
            path.removeLast();
        }
    }

    /** Moves the root's content to a new node, splits that, and makes the root their parent. */
    private void splitRoot(Frame rootFrame, ChangeGroup group, MemorySegment key, long value) {
        Frame left = pool.allocate();
        left.lockExclusive();
        group.add(left);
        MemorySegment rootPage = rootFrame.data();
        left.data().copyFrom(rootPage);
        left.markDirty();
        Split split = split(left, group, key, value);
        int level = Page.level(rootPage);
        Page.init(rootPage, Page.TYPE_INNER);
        Page.level(rootPage, level + 1);
        Page.aux(rootPage, left.pageId());
        Node.insertAt(rootPage, 0, split.separator(), split.right());
    }

    /**
     * Splits a full node around a pending cell, which ends up in one of the halves. The new node joins the group of the
     * operation: it stays latched until the whole split is journaled.
     */
    private Split split(Frame leftFrame, ChangeGroup group, MemorySegment key, long value) {
        Frame rightFrame = pool.allocate();
        rightFrame.lockExclusive();
        group.add(rightFrame);
        MemorySegment left = leftFrame.data();
        MemorySegment right = rightFrame.data();
        Page.init(right, Page.type(left));
        Page.level(right, Page.level(left));
        MemorySegment separator = Page.type(left) == Page.TYPE_LEAF
                ? splitLeaf(left, right, rightFrame.pageId(), key, value)
                : splitInner(left, right, key, value);
        leftFrame.markDirty();
        rightFrame.markDirty();
        return new Split(separator, rightFrame.pageId());
    }

    private static MemorySegment splitLeaf(
            MemorySegment left, MemorySegment right, long rightId, MemorySegment key, long value) {
        int count = Page.slotCount(left);
        int position = Node.position(Node.search(left, key));
        boolean appending = position == count && Page.link(left) == Page.NO_LINK;
        int at = appending ? count : splitPoint(left);
        Node.moveCells(left, at, count, right);
        Page.truncate(left, at);
        Page.link(right, Page.link(left));
        Page.link(left, rightId);
        if (position < at) {
            Node.insertAt(left, position, key, value);
        } else {
            Node.insertAt(right, position - at, key, value);
        }
        return Node.copyKey(right, 0);
    }

    private static MemorySegment splitInner(MemorySegment left, MemorySegment right, MemorySegment key, long value) {
        int count = Page.slotCount(left);
        int at = splitPoint(left);
        MemorySegment separator = Node.copyKey(left, at);
        Page.aux(right, Node.value(left, at));
        Node.moveCells(left, at + 1, count, right);
        Page.truncate(left, at);
        MemorySegment target = Node.compare(separator, 0, (int) separator.byteSize(), key) > 0 ? left : right;
        Node.insertAt(target, Node.position(Node.search(target, key)), key, value);
        return separator;
    }

    /** Returns the slot that splits the cells of a full node into two halves of similar size. */
    private static int splitPoint(MemorySegment page) {
        int count = Page.slotCount(page);
        int total = 0;
        for (int slot = 0; slot < count; slot++) {
            total += Page.length(page, slot) + Page.SLOT_SIZE;
        }
        int at = 0;
        int size = 0;
        while (at < count - 1 && size < total / 2) {
            size += Page.length(page, at) + Page.SLOT_SIZE;
            at++;
        }
        return Math.max(at, 1);
    }

    private record Split(MemorySegment separator, long right) {}
}
