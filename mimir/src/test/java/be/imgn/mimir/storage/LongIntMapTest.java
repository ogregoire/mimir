package be.imgn.mimir.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LongIntMapTest {

    @Test
    void behavesLikeHashMapUnderRandomOperations() {
        LongIntMap map = new LongIntMap();
        Map<Long, Integer> model = new HashMap<>();
        Random random = new Random(42);
        for (int i = 0; i < 200_000; i++) {
            long key = random.nextInt(500);
            switch (random.nextInt(3)) {
                case 0 -> {
                    map.put(key, i);
                    model.put(key, i);
                }
                case 1 -> {
                    map.remove(key);
                    model.remove(key);
                }
                default -> assertThat(map.get(key)).isEqualTo(model.getOrDefault(key, LongIntMap.ABSENT));
            }
        }
        assertThat(map.size()).isEqualTo(model.size());
        model.forEach((key, value) -> assertThat(map.get(key)).isEqualTo(value));
    }
}
