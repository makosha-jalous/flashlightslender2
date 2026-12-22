package com.example.slenderflashlight.client;

import com.example.slenderflashlight.FlashlightItem;
import com.example.slenderflashlight.SlenderFlashlightMod;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.math.Matrix4f;
import com.mojang.math.Vector3f;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.ArrayList;
import java.util.List;

/**
 * First-person flashlight with a Minecraft-style box hand, walking/running arc and idle breathing.
 */
@Mod.EventBusSubscriber(modid = SlenderFlashlightMod.ID, value = Dist.CLIENT)
public class FlashlightClient {

    // ---------- положение фонарика (как было) ----------
    // fitted by computer to the screenshot of the original game for flashlight_mesh_with_hand5 (rough: tune these 6 numbers by eye in the game)
    private static float FLASH_X = 2.1780f;
    private static float FLASH_Y = -1.0390f;
    private static float FLASH_Z = -0.8570f;
    private static float FLASH_SCALE = 2.1000f;
    private static float FLASH_YAW = -22.2320f;
    private static float FLASH_PITCH = -10.9860f;
    private static float FLASH_ROLL = 13.8660f;
    // ---------- the pose of the RUN and the SPRINT: its own, NOT tied to the pose of the rest and the walk ----------
    // The hand with the flashlight simply flows into it when the run starts and back into the rest / walk pose when it ends (POSE_BLEND_TIME: 1 s each way).
    private static final float RUN_FLASH_X = 2.1780f;
    private static final float RUN_FLASH_Y = -0.6160f;
    private static final float RUN_FLASH_Z = -0.7820f;
    private static final float RUN_FLASH_SCALE = 2.1000f;
    private static final float RUN_FLASH_YAW = -22.2320f;
    private static final float RUN_FLASH_PITCH = -32.9000f;
    private static final float RUN_FLASH_ROLL = 13.8660f;
    /** speed of the change of the pose: 1 - e^(-30 t) = 95 % in 0.1 s. (The camera mod uses the same rate for the field of view.) */
    private static final float POSE_BLEND_TIME = 1.0f;   // seconds for the full transition, both directions
    private static float poseT;         // linear progress 0..1, poseBlend is its smooth version
    private static float poseBlend;     // 0 = the rest / walk pose, 1 = the run / sprint pose

    /** running: how far the head swings from side to side (degrees about the wrist). Minus sign = the other direction. */
    /** how strong the TURNS of the flashlight head are (left-right, up-down, roll): the springs and the walking / running swing. 1 = as before. */
    private static final float HEAD_TURN_SCALE_WALK = 0.550f;   // walking
    private static final float HEAD_TURN_SCALE_RUN = 1.350f;    // running / sprint (smooth change between the two by the gait)
    private static final float RUN_HEAD_YAW = 15.000f;     // was 13: the video of the run shows the head swings only ~1.6x as far as the forearm (see RUN_AMP_X)
    private static final float RUN_HEAD_ROLL = -1.000f;
    /** the same swing of the head of the flashlight when WALKING: as much smaller as the old walking arc was smaller than the running one (0.036 / 0.070). */
    private static final float WALK_HEAD_YAW = -5.000f;   // (kept as it was)
    private static final float WALK_HEAD_ROLL = 1.000f;
    /** the old arc of the hand (kept as it was): sideways and the height of the upper arc, walking / running. */
    private static final float WALK_AMP_X = 0.0150f;
    /** RUN (video of the original): the forearm slides +-47 px (of 854) sideways, was +-30. */
    /** ONE knob for the run: how wide the hand swings (x1.0 = previous version). Video comparison: ours was ~1.6x narrower than the original. */
    private static final float RUN_SWING_GAIN = 0.950f;
    private static final float RUN_AMP_X = 0.1850f; // run swing from the video: forearm ~±47 px of 854 (earlier px->unit conversion was wrong, so this was too small)
    /** RUN (video): the up-down movement of the run is NOT a bounce twice per swing; it is ONE wave with the side swing: the hand goes right = down (+-19 px of 480). */
    private static final float RUN_DIAG_Y = 0.0650f;
    private static final float WALK_AMP_Y = 0.0130f; // walk: the hand+forearm lift per step (was 0.020 = too small; the original: forearm lifts more than the head)
    private static final float RUN_AMP_Y = 0.040f;
    /**
     * SPRINT (NEW, Sprint.txt): after a screamer of Slenderman the next run is a sprint (the Slenderman mod puts a speed modifier with this id on
     * the player; the game sends it to the client, so we only look for it). 2 steps and 2 half-swings (left, right) in a second = one full swing
     * per second. The size of the swing of the arc and of the head, in parts of the run (1 = as in the run).
     */
    private static final java.util.UUID SPRINT_ID = java.util.UUID.fromString("5b0d6a1e-3c2f-4a77-9d4e-51e0a7b1c0de");
    private static final boolean SPRINT_ENABLED = true;
    private static final float SPRINT_RATE = 6.2800f;
    private static final float SPRINT_AMP_MUL = 1.350f;
    /**
     * WAVE (NEW, from the original): the walk moves the hand like a WAVE. The step lifts the FOREARM (a turn about the elbow, which is out of the
     * picture, down and to the right of the wrist), and the lift reaches the tip of the flashlight a moment LATER (a second turn about the wrist, late by
     * WAVE_LAG). The side swing of the tip is late too (WAVE_SIDE_LAG). The bobbing (the jump of every step) is stronger. All of it goes with the real
     * step phase, so it is the same in the walk, the run and the sprint (smaller / bigger by the gait). WAVE_ENABLED = false: exactly as before.
     */
    private static final boolean WAVE_ENABLED = true;
    private static final float WAVE_BOB_GAIN = 3.250f;     // the jump of every step: x1.15 (1 = as before). The original: about +-10 px of 480
    private static final float WAVE_FOREARM_DEG = 0.000f;  // the forearm lifts by this angle at every step (about the elbow). The original is almost RIGID: +-1 degree
    private static final float WAVE_TIP_DEG = -1.450f;       // the tip of the flashlight nods by this angle (about the wrist), late
    private static final float WAVE_LAG = 0.700f;           // radians of the step phase (0.7 = about 40 degrees = 1.5 frames at 30 fps): how late the tip is
    private static final float WAVE_SIDE_LAG = 1.000f;      // how late the side swing of the head is
    /** where the elbow is: further back along the arm than the wrist (GUESS: the arm goes down and to the right, out of the picture). */
    private static final Vec3 ELBOW = new Vec3(1.8397 + 0.6, -0.4561 - 1.0, -0.8130 + 1.0);
    /**
     * The WAVE only nods the model FRONT / BACK (a turn about the left-right axis: the forearm lifts, the tip follows later) and swings it left / right. It
     * NEVER rolls the flashlight about its own axis. The nodding is only in the WALK: in the run and in the sprint it fades out (the hand only swings
     * left / right with the steps, harder). false = the old rolling swing of the head is back (not wanted).
     */
    private static final boolean NO_ROLL = true;
    private static final float LENS_Z = -0.475f;
    /** the lens (the head) and the wrist in the coordinates of the NEW flashlight+hand model (they move with it). */
    private static final float[] LENS_LOCAL = {-0.5900f, 0.3250f, -0.8100f};

    /** the pose that is written in the code (the tuner's "Reset" goes back to it): x, y, z, scale, yaw, pitch, roll. */
    private static final float[] DEFAULT_POSE = {FLASH_X, FLASH_Y, FLASH_Z, FLASH_SCALE, FLASH_YAW, FLASH_PITCH, FLASH_ROLL};
    public static float[] defaultPose() { return DEFAULT_POSE.clone(); }
    public static float[] getPose() { return new float[]{FLASH_X, FLASH_Y, FLASH_Z, FLASH_SCALE, FLASH_YAW, FLASH_PITCH, FLASH_ROLL}; }
    /** used by FlashlightTuner: changes the pose of the flashlight with the hand and moves the lens / wrist points with it. */
    public static void setPose(float[] p) {
        FLASH_X = p[0]; FLASH_Y = p[1]; FLASH_Z = p[2]; FLASH_SCALE = p[3];
        FLASH_YAW = p[4]; FLASH_PITCH = p[5]; FLASH_ROLL = p[6];
        LENS = toRig(LENS_LOCAL[0], LENS_LOCAL[1], LENS_LOCAL[2]);
    }

    // ---------- РУКА ИЗ МОДЕЛИ (Blockbench) ----------
    /** the hand as an ordinary item model: assets/slenderflashlight/models/item/flashlight_hand.json (open it in Blockbench). */
    public static final ResourceLocation HAND_MODEL = new ResourceLocation(SlenderFlashlightMod.ID, "item/flashlight_hand");
    /** true = the hand comes from the model file; false (or the file is missing) = the old hand made of two boxes below. */
    private static final boolean HAND_FROM_MODEL = true;

    // ---------- РУКА: цвет и размеры (можно крутить) ----------
    // Цвет кожи (бежевый как на твоём рисунке). Значения 0..1.
    private static final float HAND_R = 0.93f;
    private static final float HAND_G = 0.80f;
    private static final float HAND_B = 0.68f;
    // Верхний прямоугольник (рука): откуда начинается на фонарике, куда идёт, толщина и длина.
    private static final double ARM_GX = 0.20, ARM_GY = -0.05, ARM_GZ = 0.10;
    private static final double ARM_YAW = 20.0, ARM_ELEV = -15.0;
    private static final double ARM_WIDTH = 0.26;
    private static final double ARM_LENGTH = 1.5;
    // Нижний маленький прямоугольник (три пальца под фонариком), координаты в модели фонарика.
    // Центр и ПОЛОВИНЫ размеров по X (ширина), Y (толщина), Z (длина вдоль фонарика).
    private static final double FING_CX = 0.0, FING_CY = -0.19, FING_CZ = 0.04;
    private static final double FING_HX = 0.17, FING_HY = 0.05, FING_HZ = 0.11;

    // ---------- ходьба / бег ----------
    // Walking (with the camera: Slowness II): the hand goes along a wave - side to side, with a snake-like up/down wave
    // (1.5 waves from one end to the other). Running (Slowness I): a wide swing from side to side along an UPPER arc.
    // The speed of the steps follows the REAL speed of the player (so Slowness 1 / 2 changes it by itself).
    /** One full swing (right and back) = two steps. Walking: a step every 0.8 s (a swing 1.6 s); running: a step every 0.6 s (a swing 1.2 s). */
    private static final float WALK_RATE = 4.1888f;   // the original (video): one full swing left-right = 1.47 s
    private static final float RUN_RATE = 5.7120f;   // the original (video): one swing = 1.1 s

    // ---------- плавное «дыхание» в покое ----------
    private static final float IDLE_X = 0.0072f;
    private static final float IDLE_Y = 0.0088f;

    private static final float SLIDE_X = 0.80f;
    private static final float SLIDE_Y = -0.35f;
    private static final float SLIDE_Z = 0.10f;
    private static final float SLIDE_SPEED = 6.5f;
    /** пружинный перелёт при ВКЛЮЧЕНИИ (0 = как раньше). Выключение не меняется. */
    private static final float APPEAR_OVERSHOOT = 0.12f;

    /**
     * THE TWO SHORT ANIMATIONS OF THE ORIGINAL (video): switching on = the flashlight comes up from the bottom right corner, flies a little
     * too far up and to the left and a spring pulls it back into its place; switching off = it drops fast (0.1 s) to the left, towards the
     * middle of the lower edge. false = the old soft slide in and out (SLIDE_*, APPEAR_OVERSHOOT). Nothing else (walking, the pose) is touched.
     */
    private static final boolean ORIGINAL_APPEAR = true;
    private static final float APPEAR_TIME = 0.500f;     // how long the whole switching on lasts (the spring settles)
    private static final float APPEAR_OMEGA = 19.50f;      // the stiffness of the spring (bigger = faster)
    private static final float APPEAR_ZETA = 0.620f;     // the damping (smaller = it swings further over: 0.5 is about +16 %)
    /** where the hand is thrown from when switched on: the bottom right (right + down), so it flies UP and to the LEFT and a bit over its place. (the old SLIDE_* is for ORIGINAL_APPEAR = false) */
    private static final float APPEAR_FROM_X = -1.340f, APPEAR_FROM_Y = -1.740f, APPEAR_FROM_Z = 0.720f;
    private static final float EXIT_TIME = 0.10f;       // switching off: 0.1 s
    private static final float EXIT_X = -0.90f;         // where it goes when it is switched off (the same units as SLIDE_*): left ...
    private static final float EXIT_Y = -0.60f;         // ... and down, to the middle of the lower edge
    private static final float EXIT_Z = 0.05f;

    private static float spring(float p) {
        float t = p * APPEAR_TIME, z = APPEAR_ZETA, wn = APPEAR_OMEGA;
        float root = (float) Math.sqrt(1f - z * z);
        float wd = wn * root, e = (float) Math.exp(-z * wn * t);
        return 1f - e * ((float) Math.cos(wd * t) + z / root * (float) Math.sin(wd * t));
    }

    /** moves the hand to the place it has in this moment of switching on / off. */
    private static void slideOffset(PoseStack ps) {
        float k = 1f - easeAppear(appear);
        if (ORIGINAL_APPEAR && !lastOn) ps.translate(k * EXIT_X, k * EXIT_Y, k * EXIT_Z);
        else if (ORIGINAL_APPEAR) ps.translate(k * APPEAR_FROM_X, k * APPEAR_FROM_Y, k * APPEAR_FROM_Z);
        else ps.translate(k * SLIDE_X, k * SLIDE_Y, k * SLIDE_Z);
    }

    private static float easeAppear(float a) {
        if (ORIGINAL_APPEAR) {
            if (!lastOn) return a;                                   // off: straight and fast
            return spring(a) + (1f - spring(1f)) * a * a * a;        // on: the spring (the last bit is bent to exactly 1)
        }
        float s = a * a * (3f - 2f * a);
        if (lastOn && a < 1f) s += APPEAR_OVERSHOOT * (float) Math.sin(Math.PI * a) * s;
        return s;
    }

    private static final int RAYS = 5;
    private static final int RING = 20;
    private static final float RAY_OFFSET = 28.2f;
    private static final float RAY_HALF_ANGLE = 13.9f;
    private static final float RAY_START_RADIUS = 0.095f;
    private static final float RAY_LENGTH = 1.4f;
    private static final float RAY_MID = 0.35f;
    private static final float RAY_ALPHA = 0.06f;      // was 0.10: the cone is 40% more transparent (also in the long-range mode)
    private static final double RAY_PHASE = 1.771;
    private static final double SPIN = 0.12;

    private static Vec3 LENS = toRig(LENS_LOCAL[0], LENS_LOCAL[1], LENS_LOCAL[2]);
    /** the pivot of the springs and of the swing: the wrist. A FIXED point of the screen (where the correct arc was made), it does not move when the pose of the model is tuned. */
    private static final Vec3 WRIST = new Vec3(1.8397, -0.4561, -0.8130);

    // ---------- сетка руки ----------
    private static final Vec3 LIGHT_DIR = new Vec3(-0.35, 0.75, 0.55).normalize();
    /** Вершины: по 4 числа (x, y, z, затенение). */
    private static final float[] ARM = buildArm();
    private static final float[] FINGERS = buildFingers();

    private static void applyFlashTransform(PoseStack ps) {
        float b = poseBlend;
        ps.translate(Mth.lerp(b, FLASH_X, RUN_FLASH_X), Mth.lerp(b, FLASH_Y, RUN_FLASH_Y), Mth.lerp(b, FLASH_Z, RUN_FLASH_Z));
        ps.mulPose(Vector3f.YP.rotationDegrees(Mth.lerp(b, FLASH_YAW, RUN_FLASH_YAW)));
        ps.mulPose(Vector3f.XP.rotationDegrees(Mth.lerp(b, FLASH_PITCH, RUN_FLASH_PITCH)));
        ps.mulPose(Vector3f.ZP.rotationDegrees(Mth.lerp(b, FLASH_ROLL, RUN_FLASH_ROLL)));
        float sc = Mth.lerp(b, FLASH_SCALE, RUN_FLASH_SCALE);
        ps.scale(sc, sc, sc);
    }

    private static Vec3 toRig(double x, double y, double z) {
        PoseStack tmp = new PoseStack();
        applyFlashTransform(tmp);
        com.mojang.math.Vector4f v = new com.mojang.math.Vector4f((float) x, (float) y, (float) z, 1f);
        v.transform(tmp.last().pose());
        return new Vec3(v.x(), v.y(), v.z());
    }

    // =====================================================================
    //  Рука из двух прямоугольников (в стиле Minecraft)
    // =====================================================================

    private static Vec3 dirOf(double yawDeg, double elevDeg) {
        double yaw = Math.toRadians(yawDeg), el = Math.toRadians(elevDeg);
        return new Vec3(Math.cos(el) * Math.cos(yaw), Math.sin(el), Math.cos(el) * Math.sin(yaw));
    }

    /** Длинный прямоугольник сверху. Начало спрятано внутри фонарика, чтобы не было зазоров. */
    private static float[] buildArm() {
        List<float[]> out = new ArrayList<>();
        Vec3 d = dirOf(ARM_YAW, ARM_ELEV).normalize();
        double hide = 0.12;
        Vec3 start = toRig(ARM_GX, ARM_GY, ARM_GZ).subtract(d.scale(hide));
        double length = ARM_LENGTH + hide;
        Vec3 helper = Math.abs(d.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
        Vec3 un = d.cross(helper).normalize();
        Vec3 u = un.scale(ARM_WIDTH / 2);
        Vec3 v = d.cross(un).normalize().scale(ARM_WIDTH / 2);
        addBox(out, start.add(d.scale(length / 2)), u, v, d.scale(length / 2));
        return flatten(out);
    }

    /** Маленький прямоугольник под фонариком («три пальца»). */
    private static float[] buildFingers() {
        List<float[]> out = new ArrayList<>();
        addBox(out, new Vec3(FING_CX, FING_CY, FING_CZ),
                new Vec3(FING_HX, 0, 0), new Vec3(0, FING_HY, 0), new Vec3(0, 0, FING_HZ));
        return flatten(out);
    }

    private static float[] flatten(List<float[]> out) {
        float[] arr = new float[out.size() * 4];
        for (int i = 0; i < out.size(); i++) System.arraycopy(out.get(i), 0, arr, i * 4, 4);
        return arr;
    }

    /** Коробка: центр c и три «полу-оси» ax, ay, az. */
    private static void addBox(List<float[]> out, Vec3 c, Vec3 ax, Vec3 ay, Vec3 az) {
        Vec3[] axes = {ax, ay, az};
        for (int i = 0; i < 3; i++) {
            Vec3 a = axes[i], b = axes[(i + 1) % 3], d = axes[(i + 2) % 3];
            for (int sgn = -1; sgn <= 1; sgn += 2) {
                Vec3 fc = c.add(a.scale(sgn));
                Vec3 n = a.scale(sgn).normalize();
                float shade = 0.72f + 0.28f * (float) Math.max(0.0, n.dot(LIGHT_DIR));
                Vec3 p0 = fc.add(b).add(d), p1 = fc.subtract(b).add(d);
                Vec3 p2 = fc.subtract(b).subtract(d), p3 = fc.add(b).subtract(d);
                pushTri(out, p0, p1, p2, shade);
                pushTri(out, p0, p2, p3, shade);
            }
        }
    }

    private static void pushTri(List<float[]> out, Vec3 a, Vec3 b, Vec3 c, float shade) {
        out.add(new float[]{(float) a.x, (float) a.y, (float) a.z, shade});
        out.add(new float[]{(float) b.x, (float) b.y, (float) b.z, shade});
        out.add(new float[]{(float) c.x, (float) c.y, (float) c.z, shade});
    }

    private static void drawMesh(float[] d, Matrix4f m, float lightFactor) {
        BufferBuilder bb = Tesselator.getInstance().getBuilder();
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        bb.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i < d.length; i += 4) {
            float sh = d[i + 3] * lightFactor;
            bb.vertex(m, d[i], d[i + 1], d[i + 2]).color(HAND_R * sh, HAND_G * sh, HAND_B * sh, 1f).endVertex();
        }
        BufferUploader.drawWithShader(bb.end());
        RenderSystem.enableCull();
    }

    // =====================================================================
    //  Анимация
    // =====================================================================

    private static float kick, lastYaw, lastPitch, time, appear;
    private static float moveAmt, runAmt, sprintAmt, phase;
    private static boolean swInit, lastOn;
    /** the hand springs (HandMotion): the pose of this frame {right, up, forward, roll, turn, tilt}. */
    private static final float[] hp = new float[6];
    private static long lastNs;
    private static final long START_NS = System.nanoTime();
    /** true when the motion of this frame was already updated BEFORE the world was drawn (the shader needs it early). */
    private static boolean preUpdated;

    /**
     * What the shader gets: how far (sideways, in hand units) the LENS is moved from its rest place by the whole motion of the hand
     * (the springs: walk, run, look, strafe, fall; the breathing; the swing of the head). The circle of light follows the lens.
     */
    private static float shaderX() {
        PoseStack t = new PoseStack();
        sigMode = true;                       // the breathing is left out of the number for the shader while the player stands still
        applyMotion(t, 0f);
        sigMode = false;
        com.mojang.math.Vector4f v = new com.mojang.math.Vector4f((float) LENS.x, (float) LENS.y, (float) LENS.z, 1f);
        v.transform(t.last().pose());
        // how far the lens moved SIDEWAYS ON THE SCREEN, written in the old units (the pack was tuned for a lens 1.509 deep),
        // so it does not matter where the model stands
        float restD = Math.max(0.05f, (float) -LENS.z), curD = Math.max(0.05f, -v.z());
        // the same for the VERTICAL offset (up = +); FlashlightFocus sends it to the shader pack in the main hand marker
        shaderYv = (v.y() / curD - (float) LENS.y / restD) * 1.509f;
        return (v.x() / curD - (float) LENS.x / restD) * 1.509f;
    }

    /**
     * AT REST the circle of light stands still (the breathing of the hand is slow, and the light moves in steps of the marker items, so the
     * circle would twitch). true = while the player stands on the ground and does not walk, the breathing is not counted in the number that goes
     * to the shader (the hand itself still breathes); turning the head, walking, running, jumping: everything moves as before.
     * false = as it was.
     */
    private static final boolean REST_FREEZE = true;
    /** 1 = the breathing counts, 0 = it does not (changes smoothly). */
    private static float breathSig = 1f;
    private static boolean sigMode;

    /** how far (up = +, hand units, the same scale as the sideways number) the lens is above its rest place; set by frameUpdate. */
    private static float shaderYv;
    public static float frameY() { return shaderYv; }

    /**
     * Called by FlashlightFocus once per frame BEFORE the world is drawn: moves the hand one step and returns its exact
     * sideways offset (the same number the hand is drawn with). The shader pack gets it through the marker in the off hand,
     * so the circle of light moves in step with the hand, frame by frame, without guessing.
     */
    public static float frameUpdate(LocalPlayer p, boolean on, float pt) {
        updateSway(p, pt, on);
        preUpdated = true;
        return shaderX();
    }

    private static void updateSway(LocalPlayer p, float pt, boolean on) {
        long now = System.nanoTime();
        float dt = swInit ? Math.min(0.05f, (now - lastNs) / 1e9f) : 0.016f;
        boolean longPause = swInit && (now - lastNs) > 300_000_000L;
        lastNs = now;
        float yaw = p.getViewYRot(pt), pitch = p.getViewXRot(pt);
        if (!swInit) { lastYaw = yaw; lastPitch = pitch; lastOn = on; swInit = true; }
        float dy = Mth.wrapDegrees(yaw - lastYaw), dp = pitch - lastPitch;
        lastYaw = yaw; lastPitch = pitch;
        if (longPause) HandMotion.reset();

        if (on != lastOn) { kick = 1f; lastOn = on; }
        kick *= (float) Math.exp(-dt * 10f);
        time += dt;

        float target = on ? 1f : 0f;
        float slideSpeed = ORIGINAL_APPEAR ? (on ? 1f / APPEAR_TIME : 1f / EXIT_TIME) : SLIDE_SPEED;
        appear += Mth.clamp(target - appear, -dt * slideSpeed, dt * slideSpeed);

        // Ходьба / бег: амплитуда и скорость плавно нарастают и затухают
        double speed = p.getDeltaMovement().horizontalDistance();
        boolean moving = p.isOnGround() && speed > 0.04;
        boolean running = moving && p.isSprinting();
        float k = 1f - (float) Math.exp(-dt * 7f);
        moveAmt += ((moving ? 1f : 0f) - moveAmt) * k;
        runAmt += ((running ? 1f : 0f) - runAmt) * k;
        // the pose of the hand: its own fast change (about 100 ms); the lens follows the pose, so the light does too
        float oldBlend = poseBlend;
        float step = dt / POSE_BLEND_TIME;
        poseT = running ? Math.min(1f, poseT + step) : Math.max(0f, poseT - step);
        poseBlend = poseT * poseT * (3f - 2f * poseT);   // smoothstep: soft start and soft end
        if (Math.abs(poseBlend - oldBlend) > 1e-5f) LENS = toRig(LENS_LOCAL[0], LENS_LOCAL[1], LENS_LOCAL[2]);
        boolean sprinting = SPRINT_ENABLED && running && isSprintMode(p);
        sprintAmt += ((sprinting ? 1f : 0f) - sprintAmt) * k;
        HandMotion.setSprint(sprinting);
        boolean calm = REST_FREEZE && !moving && moveAmt < 0.05f && p.isOnGround();
        breathSig += ((calm ? 0f : 1f) - breathSig) * (1f - (float) Math.exp(-dt * (calm ? 6f : 12f)));
        // fixed pace (the camera always gives Slowness II walking / Slowness I running): 1.5 s and 0.5 s per swing
        if (moving) phase += dt * Mth.lerp(sprintAmt, Mth.lerp(runAmt, WALK_RATE, RUN_RATE), SPRINT_RATE);
        if (phase > 6.2831853f) phase -= 6.2831853f;
        gaitNs = now;

        // the springs of the hand (see HandMotion): the speeds in blocks per second, along the view and sideways
        net.minecraft.world.phys.Vec3 dm = p.getDeltaMovement();
        double rad = Math.toRadians(yaw);
        float fwd = (float) (dm.x * -Math.sin(rad) + dm.z * Math.cos(rad)) * 20f;
        float right = (float) (dm.x * -Math.cos(rad) + dm.z * -Math.sin(rad)) * 20f;
        // up: in the air the real fall / jump speed; on the ground only the climbing (the constant pull of the gravity is not a fall)
        float up = p.isOnGround() ? (float) (p.getY() - p.yo) * 20f : (float) dm.y * 20f;
        boolean sprint = p.isSprinting() && (speed > 0.04 || !p.isOnGround());
        HandMotion.setViewPitch(-pitch);
        HandMotion.update(dt, fwd, right, up, p.isOnGround(), sprint, dy, -dp);
        HandMotion.pose(hp);
    }

    /** the Slenderman mod has made the run of this player a sprint (the speed modifier with SPRINT_ID is on him). */
    private static boolean isSprintMode(LocalPlayer p) {
        net.minecraft.world.entity.ai.attributes.AttributeInstance a = p.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        return a != null && a.getModifier(SPRINT_ID) != null;
    }

    private static long gaitNs, lastHeldNs;
    private static float heldTime;

    /**
     * Read by the camera mod (by reflection) so the view and the hand swing in step:
     * {phase, how much the player walks 0..1, how much he runs 0..1, 1 if this is live, how much he SPRINTS 0..1}.
     */
    public static float[] gaitState() {
        boolean live = (System.nanoTime() - gaitNs) < 250_000_000L;
        return new float[]{phase, moveAmt, runAmt, live ? 1f : 0f, sprintAmt};
    }

    /**
     * The motion of the hand as one transform (used for drawing AND for the circle of light, so they always agree):
     * the breathing at rest, then the springs of HandMotion (walk / run bob, the lag when the head turns, the lean when
     * strafing, the fall and the landing, the lower and closer pose of the run), the swing of the head of the flashlight when
     * running. The springs turn the hand about the WRIST.
     */
    private static void applyMotion(PoseStack ps, float equip) {
        float idle = (1f - moveAmt * 0.6f) * (sigMode ? breathSig : 1f);
        float headTurnScale = Mth.lerp(runAmt, HEAD_TURN_SCALE_WALK, HEAD_TURN_SCALE_RUN);
        float bx = ((float) Math.sin(time * 0.9f) * IDLE_X + (float) Math.sin(time * 0.37f + 1.3f) * IDLE_X * 0.5f) * idle;
        float by = ((float) Math.sin(time * 1.25f) * IDLE_Y + (float) Math.sin(time * 0.55f) * IDLE_Y * 0.45f) * idle;
        float bRoll = (float) Math.sin(time * 0.8f) * 1.3f * idle;
        float bPitch = (float) Math.sin(time * 1.25f + 0.8f) * 1.0f * idle;

        // the old arc of the hand, as it was (only the movement: no roll, no tilt, the springs below are not touched):
        // x = sin(phase), y = cos(2 * phase) = the middle is the highest point; smaller when walking
        float sprintMul = 1f + (SPRINT_AMP_MUL - 1f) * sprintAmt;
        float wx = (float) Math.sin(phase) * Mth.lerp(runAmt, WALK_AMP_X, RUN_AMP_X * RUN_SWING_GAIN) * sprintMul * moveAmt;
        float wyWalk = (float) Math.cos(2 * phase) * WALK_AMP_Y * (WAVE_ENABLED ? WAVE_BOB_GAIN : 1f);    // walking: a bounce at every step
        float wyRun = -(float) Math.sin(phase) * RUN_DIAG_Y * RUN_SWING_GAIN;                                        // running: down when the hand is on the right
        float wy = Mth.lerp(runAmt, wyWalk, wyRun) * sprintMul * moveAmt;

        // the position spring: x right, y up, z FORWARD in the original = -z here
        ps.translate(bx + hp[0] + wx, by + hp[1] + wy - equip * 0.6f, -hp[2]);
        ps.mulPose(Vector3f.ZP.rotationDegrees(bRoll));
        ps.mulPose(Vector3f.XP.rotationDegrees(kick * 4f + bPitch));
        // WAVE, part 1: the step lifts the forearm (a turn about the left-right axis through the elbow; positive = the tip goes up)
        if (WAVE_ENABLED && moveAmt > 0.001f) {
            float walkOnly = 1f - runAmt;                      // no nodding in the run and in the sprint
            float lift = (float) Math.cos(2 * phase) * WAVE_FOREARM_DEG * walkOnly * moveAmt;
            ps.translate(ELBOW.x, ELBOW.y, ELBOW.z);
            ps.mulPose(Vector3f.XP.rotationDegrees(lift));       // about the left-right axis: positive = the front goes UP
            ps.translate(-ELBOW.x, -ELBOW.y, -ELBOW.z);
        }
        // the rotation spring about the wrist. Original's signs: Y + = turns to the right, X + = the top goes left, Z + = the front goes up
        ps.translate(WRIST.x, WRIST.y, WRIST.z);
        // (the response to the turning of the view is the same in the run as in the walk: HEAD_TURN_SCALE_WALK)
        ps.mulPose(Vector3f.YP.rotationDegrees(-hp[4] * HEAD_TURN_SCALE_WALK));
        ps.mulPose(Vector3f.ZP.rotationDegrees(hp[3] * HEAD_TURN_SCALE_WALK));
        ps.mulPose(Vector3f.XP.rotationDegrees(hp[5] * HEAD_TURN_SCALE_WALK));
        // WALKING and RUNNING: the head of the flashlight swings from side to side (smaller when walking); the cone of light follows it
        if (moveAmt > 0.001f) {
            float sw = (float) Math.sin(WAVE_ENABLED ? phase - WAVE_SIDE_LAG * (1f - runAmt) : phase) * moveAmt;
            ps.mulPose(Vector3f.YP.rotationDegrees(-sw * Mth.lerp(runAmt, WALK_HEAD_YAW, RUN_HEAD_YAW * RUN_SWING_GAIN) * sprintMul * headTurnScale));
            if (!NO_ROLL) ps.mulPose(Vector3f.ZP.rotationDegrees(sw * Mth.lerp(runAmt, WALK_HEAD_ROLL, RUN_HEAD_ROLL) * sprintMul * headTurnScale));
        }
        // WAVE, part 2: the lift reaches the tip LATER: the flashlight nods about the wrist, late by WAVE_LAG
        if (WAVE_ENABLED && moveAmt > 0.001f) {
            float nod = (float) Math.cos(2 * phase - WAVE_LAG) * WAVE_TIP_DEG * (1f - runAmt) * moveAmt;
            ps.mulPose(Vector3f.XP.rotationDegrees(nod));
        }
        ps.translate(-WRIST.x, -WRIST.y, -WRIST.z);
    }

    /** Убирает ванильное покачивание руки (оно «перевёрнутой дугой»), чтобы остался только наш ход. */
    private static void cancelVanillaBob(PoseStack ps, Player pl, float pt) {
        float f = pl.walkDist - pl.walkDistO;
        float f1 = -(pl.walkDist + f * pt);
        float f2 = Mth.lerp(pt, pl.oBob, pl.bob);
        float pi = (float) Math.PI;
        float tx = Mth.sin(f1 * pi) * f2 * 0.5f;
        float ty = -Math.abs(Mth.cos(f1 * pi) * f2);
        float rz = Mth.sin(f1 * pi) * f2 * 3.0f;
        float rx = Math.abs(Mth.cos(f1 * pi - 0.2f) * f2) * 5.0f;
        ps.mulPose(Vector3f.XP.rotationDegrees(-rx));
        ps.mulPose(Vector3f.ZP.rotationDegrees(-rz));
        ps.translate(-tx, -ty, 0.0);
    }

    /**
     * What the shader pack gets (FlashlightLink): where the lens (the head) is on the screen RIGHT NOW, with the whole motion of
     * the hand (springs, walk, run, fall, breathing), and where the beam points. {lens x / 2, lens y / 2 (NDC of the hand
     * projection, 70 degrees), beam slope x, y}. The circle of light is put exactly at the lens, so it follows the head.
     */
    static float[] track(LocalPlayer pl, float pt) {
        Minecraft mc = Minecraft.getInstance();
        float ease0 = easeAppear(appear);
        float slide = 1f - ease0;
        PoseStack cur = new PoseStack();
        applyMotion(cur, 0f);
        slideOffset(cur);
        float tanH = (float) Math.tan(Math.toRadians(35.0));
        float aspect = (float) mc.getWindow().getWidth() / Math.max(1f, (float) mc.getWindow().getHeight());
        com.mojang.math.Vector4f o = new com.mojang.math.Vector4f((float) LENS.x, (float) LENS.y, (float) LENS.z, 1f);
        com.mojang.math.Vector4f d = new com.mojang.math.Vector4f(0f, 0f, -1f, 0f);
        Matrix4f m = cur.last().pose();
        o.transform(m);
        d.transform(m);
        float od = Math.max(0.05f, -o.z());
        float dd = Math.max(0.05f, -d.z());
        return new float[]{
                o.x() / od / (tanH * aspect) * 0.5f, o.y() / od / tanH * 0.5f,
                d.x() / dd / (tanH * aspect), d.y() / dd / tanH};
    }

    // ---- the zoom of the camera mod (read by reflection; without the camera mod nothing changes) ----
    private static java.lang.reflect.Method camActive, camZoom;
    private static boolean camLooked;
    /** the zoom of the camera mod: the field of view is divided by 1 + (ZOOM_MAX - 1) * zoom, ZOOM_MAX of the camera mod = 3.5. */
    private static final float CAM_ZOOM_MAX = 3.5f;
    /** the field of view of the hand projection (degrees): see track(). */
    private static final double HAND_FOV = 70.0;

    /** how much bigger the picture of the hand becomes (1 = no zoom): tan(fov / 2) / tan(fov / 2 / k). */
    private static float cameraZoomMagnification(float pt) {
        if (!camLooked) {
            camLooked = true;
            try {
                camActive = Class.forName("com.example.slendercam.client.CameraHud").getMethod("active");
                camZoom = Class.forName("com.example.slendercam.client.CameraEffects").getMethod("zoom", float.class);
            } catch (Throwable t) {
                camActive = null;
                camZoom = null;
            }
        }
        if (camActive == null || camZoom == null) return 1f;
        try {
            if (!Boolean.TRUE.equals(camActive.invoke(null))) return 1f;
            float z = ((Number) camZoom.invoke(null, pt)).floatValue();
            if (z <= 0.001f) return 1f;
            double k = 1.0 + (CAM_ZOOM_MAX - 1.0) * Math.min(1.0, z);
            double half = Math.toRadians(HAND_FOV * 0.5);
            return (float) (Math.tan(half) / Math.tan(half / k));
        } catch (Throwable t) {
            return 1f;
        }
    }

    @SubscribeEvent
    public static void onRenderHand(RenderHandEvent e) {
        ItemStack stack = e.getItemStack();
        if (!(stack.getItem() instanceof FlashlightItem)) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer pl = mc.player;
        if (pl == null) return;
        e.setCanceled(true);

        if (e.getHand() != InteractionHand.MAIN_HAND
                && FlashlightFocus.realMainHand(pl).getItem() instanceof FlashlightItem) return;

        boolean on = FlashlightItem.isOn(stack);
        if (preUpdated) preUpdated = false;        // already moved this frame (before the world was drawn)
        else updateSway(pl, e.getPartialTick(), on);
        long nowH = System.nanoTime();
        if (nowH - lastHeldNs > 200_000_000L) heldTime = 0f;
        heldTime += Math.min(0.05f, (nowH - lastHeldNs) / 1e9f);
        lastHeldNs = nowH;

        if (!on && appear <= 0.001f) return;

        PoseStack ps = e.getPoseStack();
        MultiBufferSource buf = e.getMultiBufferSource();
        int light = e.getPackedLight();
        // the hand and the flashlight are lit by the place where the player stands (sun, shade, a dark room): no forced minimum
        float brightness = Math.max(LightTexture.block(light), LightTexture.sky(light)) / 15f;
        float lightFactor = Mth.clamp(0.55f + 0.45f * brightness, 0.55f, 1f);

        // only the real equip animation counts: pressing the left mouse button (the "hit") must not move the hand
        float equip = heldTime < 0.6f ? e.getEquipProgress() : 0f;
        float ease = easeAppear(appear);
        float slide = 1f - ease;

        ps.pushPose();
        // the zoom of the camera mod: the picture comes closer, so the hand and the rays (not the light) drift out of the frame by perspective
        float zoomMag = cameraZoomMagnification(e.getPartialTick());
        if (zoomMag > 1.001f) ps.scale(zoomMag, zoomMag, 1f);
        if (mc.options.bobView().get()) {
            cancelVanillaBob(ps, pl, e.getPartialTick());
        }
        // the whole motion of the hand (springs, breathing, swing of the head); the hand keeps it in the long-range mode too
        applyMotion(ps, equip);
        slideOffset(ps);

        if (on) {
            drawRays(ps.last().pose(), Mth.clamp(ease, 0f, 1f));
        }

        // Фонарик и рука — в одной системе координат, поэтому двигаются синхронно
        ps.pushPose();
        applyFlashTransform(ps);
        mc.getItemRenderer().renderStatic(stack, ItemTransforms.TransformType.NONE, light,
                OverlayTexture.NO_OVERLAY, ps, buf, 0);
        if (buf instanceof MultiBufferSource.BufferSource bs) {
            bs.endBatch();
        }
        // the hand: from the model (everything, arm and fingers, in the coordinates of the flashlight model), or the old boxes
        BakedModel handModel = HAND_FROM_MODEL ? handModel(mc) : null;
        captureMask(mc, stack, handModel, ps);
        if (handModel != null) {
            mc.getItemRenderer().render(stack, ItemTransforms.TransformType.NONE, false, ps, buf, light,
                    OverlayTexture.NO_OVERLAY, handModel);
            if (buf instanceof MultiBufferSource.BufferSource bs2) {
                bs2.endBatch();
            }
        } else {
            drawMesh(FINGERS, ps.last().pose(), lightFactor);
        }
        ps.popPose();

        if (handModel == null) drawMesh(ARM, ps.last().pose(), lightFactor);

        ps.popPose();
    }

    /** the baked hand model, or null when the file is missing (then the old boxes are used). */
    // ---------------------------------------------------------------------------------
    //  Where the hand is on the screen (other mods use it to draw something BEHIND the hand, e.g. the glow of the pages)
    // ---------------------------------------------------------------------------------
    private static float[] mask = new float[0];
    private static long maskNs;

    /** every quad of the flashlight and of the hand, projected to the screen: x0,y0,x1,y1,x2,y2,x3,y3 in NDC (-1..1), per quad. Null when the hand was not drawn just now. */
    public static float[] handMask() {
        if (System.nanoTime() - maskNs > 150_000_000L || mask.length == 0) return null;
        return mask;
    }

    private static void captureMask(Minecraft mc, ItemStack stack, BakedModel hand, PoseStack ps) {
        try {
            Matrix4f proj = com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrix();
            float[] out = new float[8 * 600];
            int n = 0;
            BakedModel[] models = {mc.getItemRenderer().getModel(stack, mc.level, mc.player, 0), hand};
            net.minecraft.util.RandomSource rnd = net.minecraft.util.RandomSource.create(42L);
            for (BakedModel bm : models) {
                if (bm == null) continue;
                PoseStack t = new PoseStack();
                t.last().pose().multiply(ps.last().pose());
                bm.getTransforms().getTransform(ItemTransforms.TransformType.NONE).apply(false, t);
                t.translate(-0.5, -0.5, -0.5);
                Matrix4f mv = t.last().pose();
                java.util.List<net.minecraft.client.renderer.block.model.BakedQuad> quads = new java.util.ArrayList<>(bm.getQuads(null, null, rnd));
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) quads.addAll(bm.getQuads(null, d, rnd));
                for (net.minecraft.client.renderer.block.model.BakedQuad q : quads) {
                    if (n + 8 > out.length) break;
                    int[] v = q.getVertices();
                    float[] tmp = new float[8];
                    boolean ok = true;
                    for (int i = 0; i < 4 && ok; i++) {
                        com.mojang.math.Vector4f p = new com.mojang.math.Vector4f(
                                Float.intBitsToFloat(v[i * 8]), Float.intBitsToFloat(v[i * 8 + 1]), Float.intBitsToFloat(v[i * 8 + 2]), 1f);
                        p.transform(mv);
                        p.transform(proj);
                        if (p.w() < 0.05f) { ok = false; break; }
                        tmp[i * 2] = p.x() / p.w();
                        tmp[i * 2 + 1] = p.y() / p.w();
                    }
                    if (!ok) continue;
                    System.arraycopy(tmp, 0, out, n, 8);
                    n += 8;
                }
            }
            mask = java.util.Arrays.copyOf(out, n);
            maskNs = System.nanoTime();
        } catch (Throwable ignored) {
            mask = new float[0];
        }
    }

    private static BakedModel handModel(Minecraft mc) {
        BakedModel m = mc.getModelManager().getModel(HAND_MODEL);
        return m == mc.getModelManager().getMissingModel() ? null : m;
    }

    private static float pulse(int i, double t) {
        return (float) (0.9 + 0.1 * Math.sin(t * 0.8 + i * 1.7));
    }

    // =====================================================================
    //  The rays of the light: the ORIGINAL textures (one soft picture each, not split), white and transparent.
    //  The picture sits behind the head of the flashlight, grows out from under it towards the middle of the screen and turns slowly.
    // =====================================================================
    private static final ResourceLocation RAY_NORMAL = new ResourceLocation(SlenderFlashlightMod.ID, "textures/effect/flashlight_ray_normal.png");
    /** the picture: size in pixels, where the rays start (root) and where they end (tip), as fractions of the picture. */
    private static final float[] N_PIC = {440, 572, 0.6603f, 0.7487f, 0.2120f, 0.3161f};
    /** how long the rays are: in "distances from the camera to the head" (so it does not depend on the size of the model). */
    private static final float RAY_LEN_NORMAL = 0.72f, RAY_LEN_FOCUS = 0.72f;
    /** the long-range light: the same picture, the same place and angle, but this much narrower (1 = as wide as normal). */
    private static final float RAY_FOCUS_WIDTH = 0.38f;

    /**
     * THE RAYS OF THE ORIGINAL (cut out of screenshots of the game): two pictures, one for the normal light and one for the focused light.
     * true = these are used; false = the old single picture (normal + the same one narrower for the focus). The colour (RAY_R/G/B) is the same
     * as before, only the brightness is set for each picture (the pictures are not as bright as the old one).
     */
    private static final boolean ORIGINAL_RAYS = true;
    private static final ResourceLocation RAY_NEW_NORMAL = new ResourceLocation(SlenderFlashlightMod.ID, "textures/effect/flashlight_ray_new_normal.png");
    private static final ResourceLocation RAY_NEW_FOCUS = new ResourceLocation(SlenderFlashlightMod.ID, "textures/effect/flashlight_ray_new_focus.png");
    /** size, root (the head) and tip of the visible rays, as fractions of the 768 x 768 picture: the rays go to the right from the root. */
    private static final float[] NEW_PIC_NORMAL = {768, 768, 0.052f, 0.5f, 0.729f, 0.5f};
    /** the focused rays: the root is moved a little (0.052 -> 0.10) so the rays start closer to the head, just touching it. */
    private static final float[] NEW_PIC_FOCUS = {768, 768, 0.100f, 0.5f, 0.608f, 0.5f};
    /** turns the picture (degrees, + = counter-clockwise on the screen) about the head: the focused picture is aligned to the line the head looks along. */
    private static final float NEW_TURN_NORMAL = 0f, NEW_TURN_FOCUS = -9f;
    /** the same size of a picture pixel for both: the focused rays are shorter (390 px against 520 px of the picture). */
    private static final float RAY_LEN_NEW_NORMAL = 0.72f, RAY_LEN_NEW_FOCUS = 0.72f * 390f / 520f;
    /** the brightness of the new pictures (RAY_TEX_ALPHA = 0.19 was for the old, denser picture: this gives the same look). */
    private static final float RAY_NEW_ALPHA_NORMAL = 0.26f, RAY_NEW_ALPHA_FOCUS = 0.28f;
    /** how bright the rays are (0..1): raise it if they are too faint. */
    private static final float RAY_TEX_ALPHA = 0.19f;
    /**
     * the colour of the rays (red, green, blue, 0..1). The game / shader pack warms everything a little, so the rays are made
     * a bit "colder" here to look like the cold white of the circle of light. More blue = colder; (1, 1, 1) = no correction.
     */
    private static final float RAY_R = 0.55f, RAY_G = 0.68f, RAY_B = 1.0f;

    private static void drawPic(BufferBuilder bb, Matrix4f m, float[] pic, float lengthTan, float alpha, float turnDeg, float narrow) {
        float w = pic[0], h = pic[1];
        float rootU = pic[2], rootV = pic[3];
        float dxp = (pic[4] - pic[2]) * w, dyp = (pic[5] - pic[3]) * h;
        float lenPx = (float) Math.sqrt(dxp * dxp + dyp * dyp);
        double depth = Math.max(0.5, -LENS.z);
        // units per picture pixel: the rays (root -> tip) are lengthTan * depth long
        float k = (float) (lengthTan * depth) / lenPx;
        // the direction of the picture (root -> tip), and where the rays have to go: from the head to the middle of the screen
        double nat = Math.atan2(-dyp, dxp);
        double aim = Math.atan2(0.0 - LENS.y / depth, 0.0 - LENS.x / depth);
        double th = aim - nat + Math.toRadians(turnDeg);
        float cs = (float) Math.cos(th), sn = (float) Math.sin(th);
        float[][] uv = {{0f, 0f}, {1f, 0f}, {1f, 1f}, {0f, 1f}};
        // THE PICTURE ONLY FOLLOWS THE HEAD: it is a flat picture facing the screen (it is not turned or tilted with the hand), its size on the screen
        // does not change with the distance. Only the place of the lens is taken from the motion of the hand.
        com.mojang.math.Vector4f pc = new com.mojang.math.Vector4f((float) LENS.x, (float) LENS.y, (float) LENS.z, 1f);
        pc.transform(m);
        float sc = ORIGINAL_RAYS ? Math.max(0.05f, -pc.z()) / (float) depth : 1f;
        // the axis of the rays inside the picture (root -> tip), to make the picture narrower ACROSS it
        float axx = dxp / lenPx, axy = -dyp / lenPx;
        for (float[] c : uv) {
            float lx = (c[0] - rootU) * w * k, ly = -(c[1] - rootV) * h * k;
            float along = lx * axx + ly * axy;
            float px = lx - along * axx, py = ly - along * axy;
            lx = along * axx + px * narrow;
            ly = along * axy + py * narrow;
            float rx = lx * cs - ly * sn, ry = lx * sn + ly * cs;
            if (ORIGINAL_RAYS) {
                bb.vertex(pc.x() + rx * sc, pc.y() + ry * sc, pc.z() - 0.01f)
                        .color(RAY_R, RAY_G, RAY_B, alpha).uv(c[0], c[1]).endVertex();
            } else {
                bb.vertex(m, (float) LENS.x + rx, (float) LENS.y + ry, (float) LENS.z - 0.01f)
                        .color(RAY_R, RAY_G, RAY_B, alpha).uv(c[0], c[1]).endVertex();
            }
        }
    }

    private static void drawRays(Matrix4f m, float visible) {
        float foc = FlashlightFocus.amount();
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(515);
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        RenderSystem.setShader(GameRenderer::getPositionColorTexShader);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        for (int pass = 0; pass < 2; pass++) {
            boolean focus = pass == 1;
            float wgt = focus ? foc : 1f - foc;
            if (wgt <= 0.003f) continue;
            BufferBuilder bb = Tesselator.getInstance().getBuilder();
            bb.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR_TEX);
            if (ORIGINAL_RAYS) {
                RenderSystem.setShaderTexture(0, focus ? RAY_NEW_FOCUS : RAY_NEW_NORMAL);
                drawPic(bb, m, focus ? NEW_PIC_FOCUS : NEW_PIC_NORMAL, focus ? RAY_LEN_NEW_FOCUS : RAY_LEN_NEW_NORMAL,
                        (focus ? RAY_NEW_ALPHA_FOCUS : RAY_NEW_ALPHA_NORMAL) * visible * wgt, focus ? NEW_TURN_FOCUS : NEW_TURN_NORMAL, 1f);
            } else {
                RenderSystem.setShaderTexture(0, RAY_NORMAL);
                drawPic(bb, m, N_PIC, focus ? RAY_LEN_FOCUS : RAY_LEN_NORMAL,
                        RAY_TEX_ALPHA * visible * wgt, 0f, focus ? RAY_FOCUS_WIDTH : 1f);
            }
            BufferUploader.drawWithShader(bb.end());
        }
        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(515);
        RenderSystem.enableDepthTest();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
    }
}
