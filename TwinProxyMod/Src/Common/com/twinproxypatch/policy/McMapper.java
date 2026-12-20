package com.twinproxypatch.policy;

import java.nio.file.Path;
import java.util.Map;
import com.twinproxypatch.EncLoader;

/* Vape Mapper 借鉴,intermediary 类名/方法名/字段名集中映射表（空壳）。
   实现体在 McMapperC，jar 里是密文。 */
public final class McMapper {

    private static final String IMPL = "com.twinproxypatch.policy.McMapperC";
    private static final Class<?>[] S1 = {String.class};
    private static final Class<?>[] S2 = {String.class, String.class};
    private static final Class<?>[] S3 = {Map.class};
    private static final Class<?>[] S4 = {Path.class};

    private McMapper() {
    }

    public static String get(String key) {
        return (String) EncLoader.call(IMPL, "get", S1, key);
    }

    public static boolean matches(String className, String key) {
        return Boolean.TRUE.equals(EncLoader.call(IMPL, "matches", S2, className, key));
    }

    public static void applyOverrides(Map<String, String> overrides) {
        EncLoader.call(IMPL, "applyOverrides", S3, overrides);
    }

    public static void loadFromFile(Path dir) {
        EncLoader.call(IMPL, "loadFromFile", S4, dir);
    }
}
