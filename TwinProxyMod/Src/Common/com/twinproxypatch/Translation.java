package com.twinproxypatch;

/* 断线原因 → 中文翻译（空壳）。实现体在 TranslationC，jar 里是密文。 */
public final class Translation {

    private static final Class<?>[] SIG = {String.class};

    private Translation() {
    }

    public static String translateKick(String raw) {
        return (String) EncLoader.call("com.twinproxypatch.TranslationC", "translateKick", SIG, raw);
    }
}
