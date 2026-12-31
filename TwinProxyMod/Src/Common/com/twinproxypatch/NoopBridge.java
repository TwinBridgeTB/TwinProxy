package com.twinproxypatch;

/* DLL 侧 policy rewrite 桥。 */
public final class NoopBridge {

    private NoopBridge() {
    }

    /* 把任意 clientbound 包替换为同类型空实现包。 */
    public static Object makeNoop(Object packet) {
        final net.minecraft.class_2596 p = (net.minecraft.class_2596) packet;
        final net.minecraft.class_9145 t = p.method_65080();
        return new net.minecraft.class_2596() {
            @Override
            public net.minecraft.class_9145 method_65080() {
                return t;
            }

            @Override
            public void method_65081(net.minecraft.class_2547 handler) {
                // no-op：不向处理器分发任何逻辑
            }
        };
    }

    /* v1.3.3.2: 只有 PacketType、没有包实例时的空实现包。
       PacketDecoder 拿到 null 会去调 method_65080() 抛 NPE 整条连接断，
       解不出的包一律回这个对象，形态合法、分发时 no-op。 */
    public static net.minecraft.class_2596 makeNoopOfType(Object type) {
        if (!(type instanceof net.minecraft.class_9145))
            return null;
        final net.minecraft.class_9145 t = (net.minecraft.class_9145) type;
        return new net.minecraft.class_2596() {
            @Override
            public net.minecraft.class_9145 method_65080() {
                return t;
            }

            @Override
            public void method_65081(net.minecraft.class_2547 handler) {
                // no-op：不向处理器分发任何逻辑
            }
        };
    }
}
