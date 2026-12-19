package com.twinproxypatch;

import net.minecraft.class_2248;
import net.minecraft.class_2338;
import net.minecraft.class_239;
import net.minecraft.class_2680;
import net.minecraft.class_2960;
import net.minecraft.class_310;
import net.minecraft.class_3965;
import net.minecraft.class_7923;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/* 准星方块探针：F3 被精简时靠它拿方块 id 与模型来源。 */
public final class RayProbe {

    private static final Pattern P_MODEL = Pattern.compile("\"model\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern P_PARENT = Pattern.compile("\"parent\"\\s*:\\s*\"([^\"]+)\"");
    private static final String RP = "resourcepacks/bedrock-loader-resource/assets/";

    private static int tick = 0;
    private static int count = 0;
    private static String last = "";
    private static boolean off = false;

    private RayProbe() {
    }

    public static void tick(class_310 mc) {
        if (off) return;
        if (++tick % 10 != 0) return;
        if (count > 80) {
            off = true;
            PatchLog.info("[准星] 采样满 80 条，停止");
            return;
        }
        try {
            class_239 hit = mc.field_1765;
            if (mc.field_1687 == null || !(hit instanceof class_3965)) return;
            class_2338 pos = ((class_3965) hit).method_17777();
            class_2680 st = mc.field_1687.method_8320(pos);
            class_2248 b = st.method_26204();
            class_2960 id = class_7923.field_41175.method_10221(b);
            String name = id.toString();
            if (name.equals(last)) return;
            last = name;
            count++;
            PatchLog.info("[准星] " + name + " pos=" + pos + " 类=" + b.getClass().getSimpleName()
                    + " 模型=" + modelInfo(name));
        } catch (Throwable t) {
            off = true;
            PatchLog.warn("[准星] 探针失败: " + t);
        }
    }

    private static String modelInfo(String name) {
        try {
            int i = name.indexOf(':');
            String ns = i < 0 ? "minecraft" : name.substring(0, i);
            String path = i < 0 ? name : name.substring(i + 1);
            File bs = new File(System.getProperty("user.dir"), RP + ns + "/blockstates/" + path + ".json");
            if (!bs.isFile()) return "无blockstate";
            String t = new String(Files.readAllBytes(bs.toPath()), StandardCharsets.UTF_8);
            Matcher m = P_MODEL.matcher(t);
            if (!m.find()) return "blockstate无model";
            String model = m.group(1);
            if (model.indexOf(':') < 0) model = "minecraft:" + model;
            String mns = model.substring(0, model.indexOf(':'));
            String mpath = model.substring(model.indexOf(':') + 1);
            File mf = new File(System.getProperty("user.dir"), RP + mns + "/models/" + mpath + ".json");
            if (!mf.isFile()) return model + " 缺文件";
            String body = new String(Files.readAllBytes(mf.toPath()), StandardCharsets.UTF_8);
            String parent = "";
            Matcher pm = P_PARENT.matcher(body);
            if (pm.find()) parent = " parent=" + pm.group(1);
            int els = 0;
            Matcher em = Pattern.compile("\"elements\"").matcher(body);
            while (em.find()) els++;
            return model + parent + " elements=" + els;
        } catch (Throwable t) {
            return "读失败:" + t;
        }
    }
}