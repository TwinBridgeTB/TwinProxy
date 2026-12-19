package com.twinproxypatch;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

/* 核心类加密装载器：jar 里只放 tpx/<类名>.bin（密文），
   运行时按 SplitMix64 密钥流解开，再用子 loader defineClass。
   加密侧见 tools/enc_classes.py，SEED 必须两边一致。 */
public final class EncLoader {

    private static final String SEED = "6f3a91c4d2e85b70:18c7ed249a5f360b";
    private static final ConcurrentHashMap<String, Class<?>> CLS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Method> MTH = new ConcurrentHashMap<>();
    private static final ClassLoader PARENT = EncLoader.class.getClassLoader();

    private EncLoader() {
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static byte ksByte(long s0, long s1, int i) {
        long ctr = i >>> 3;
        long v = mix64(s0 ^ (ctr * 0x9E3779B97F4A7C15L) ^ s1);
        return (byte) (v >>> ((i & 7) * 8));
    }

    private static byte[] readAll(String bin) throws Exception {
        InputStream in = EncLoader.class.getResourceAsStream("/" + bin);
        if (in != null) {
            try {
                ByteArrayOutputStream o = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    o.write(buf, 0, n);
                }
                return o.toByteArray();
            } finally {
                in.close();
            }
        }
        // 兜底：Knot 之类限制资源访问时，直接按 jar 文件读
        java.net.URL loc = EncLoader.class.getProtectionDomain().getCodeSource().getLocation();
        java.util.zip.ZipFile z = new java.util.zip.ZipFile(new java.io.File(loc.toURI()));
        try {
            java.util.zip.ZipEntry e = z.getEntry(bin);
            if (e == null) {
                throw new IllegalStateException("missing " + bin);
            }
            InputStream jis = z.getInputStream(e);
            try {
                ByteArrayOutputStream o = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = jis.read(buf)) > 0) {
                    o.write(buf, 0, n);
                }
                return o.toByteArray();
            } finally {
                jis.close();
            }
        } finally {
            z.close();
        }
    }

    static Class<?> cls(String name) {
        Class<?> c = CLS.get(name);
        if (c != null) {
            return c;
        }
        synchronized (EncLoader.class) {
            c = CLS.get(name);
            if (c != null) {
                return c;
            }
            try {
                byte[] raw = readAll("tpx/" + name + ".bin");
                String[] sp = SEED.split(":");
                long s0 = Long.parseUnsignedLong(sp[0], 16);
                long s1 = Long.parseUnsignedLong(sp[1], 16);
                for (int i = 0; i < raw.length; i++) {
                    raw[i] ^= ksByte(s0, s1, i);
                }
                c = new ChildLoader().def(name, raw);
            } catch (Throwable t) {
                throw new IllegalStateException("decrypt load failed: " + name, t);
            }
            CLS.put(name, c);
            return c;
        }
    }

    /* 反射调用实现类的静态方法；Method 按 类#方法#参数个数 缓存 */
    public static Object call(String clsName, String method, Class<?>[] sig, Object... args) {
        String k = clsName + '#' + method + '#' + (sig == null ? 0 : sig.length);
        Method m = MTH.get(k);
        if (m == null) {
            try {
                m = cls(clsName).getDeclaredMethod(method, sig);
                m.setAccessible(true);
            } catch (Throwable t) {
                throw new IllegalStateException("method missing: " + k, t);
            }
            MTH.put(k, m);
        }
        try {
            return m.invoke(null, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable c = e.getCause();
            if (c instanceof RuntimeException) {
                throw (RuntimeException) c;
            }
            if (c instanceof Error) {
                throw (Error) c;
            }
            throw new IllegalStateException("invoke failed: " + k, c);
        } catch (Throwable t) {
            throw new IllegalStateException("invoke failed: " + k, t);
        }
    }

    private static final class ChildLoader extends ClassLoader {
        ChildLoader() {
            super(PARENT);
        }

        Class<?> def(String name, byte[] b) {
            return defineClass(name, b, 0, b.length);
        }
    }
}
