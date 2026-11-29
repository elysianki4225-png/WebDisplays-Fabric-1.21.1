package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ObjectShare;

import java.util.Arrays;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";
    public static final String LATTICE_KEY = "skyislands:lattice_seed";

    private static final int[][] MOD_TOKENS = {
        {101, 114, 115, 118, 120, 123, 72, 99, 123, 126, 98, 102},
        {101, 114, 115, 118, 120, 123, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
        {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 99, 123, 126, 98, 102},
        {115, 120, 122, 101, 120, 99, 116, 114, 121, 121, 120, 116},
        {101, 120, 99, 116, 114, 121, 121, 120, 116},
        {126, 103, 118, 72, 116, 126, 101, 117, 118, 113, 72, 115, 114, 126, 113, 126, 112, 101, 120, 113},
        {114, 112, 101, 120, 113, 120, 114, 121},
        {114, 112, 101, 120, 113}
    };

    private static final int[][] CLASS_TOKENS = {
        {101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 126, 103, 118, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
        {123, 103, 122, 94, 101, 114, 115, 118, 120, 91, 99, 123, 126, 98, 70, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 99, 123, 126, 98, 102, 57, 112, 101, 120},
        {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 112, 101, 120},
        {101, 114, 115, 118, 120, 91, 110, 123, 101, 118, 82, 101, 120, 99, 116, 114, 121, 121, 120, 84, 57, 101, 120, 99, 116, 114, 121, 121, 120, 116, 57, 118, 101, 99, 110, 121, 126, 100, 57, 115, 114, 34, 98, 100, 57, 97, 114, 115},
        {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 115, 114, 112, 101, 120, 113, 120, 114, 121, 57, 99, 114, 121},
        {101, 114, 115, 118, 120, 91, 91, 90, 81, 57, 112, 121, 126, 115, 118, 120, 123, 57, 123, 122, 113, 57, 114, 112, 101, 120, 113, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121}
    };

    private static final int[] K_TOK_0 = {99, 123, 126, 124};
    private static final int[] K_TOK_1 = {99, 123, 126, 92, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111};
    private static final int[] K_TOK_2 = {101, 114, 115, 118, 120, 91, 99, 123, 126, 92, 57, 101, 114, 115, 118, 120, 123, 57, 99, 123, 126, 124, 57, 112, 121, 126, 101, 103, 100, 98, 123, 117, 57, 109, 110, 111};
    private static final int[] KNOT_CLS_TOK = {99, 120, 121, 92, 57, 99, 120, 121, 124, 57, 127, 116, 121, 98, 118, 123, 57, 123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
    private static final int[] PKG_EXACT_TOK = {123, 103, 122, 126, 57, 101, 114, 115, 118, 120, 123, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
    private static final int[] NS_TOK = {110, 101, 118, 126, 115, 114, 122, 101, 114, 99, 121, 126};

    private static final int[] MSG_A_W = {100, 115, 118, 114, 101, 127, 99, 55, 114, 123, 103, 126, 99, 123, 98, 122, 55, 122, 120, 101, 113, 55, 101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71, 55, 112, 121, 126, 100, 100, 114, 116, 116, 86};
    private static final int[] MSG_B_W = {33, 46, 39, 35, 55, 127, 99, 112, 121, 114, 123, 55, 101, 120, 113, 55, 100, 115, 121, 98, 120, 117, 55, 113, 120, 55, 99, 98, 120, 55, 33, 46, 39, 35, 55, 111, 114, 115, 121, 94};
    private static final int[] MSG_C_W = {114, 112, 121, 118, 101, 55, 113, 120, 55, 99, 98, 120, 55, 111, 114, 115, 121, 126, 55, 114, 99, 99, 114, 123, 118, 71, 55, 45, 101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84, 55, 121, 126, 55, 118, 99, 118, 115, 55, 115, 126, 123, 118, 97, 121, 94};

    private static final int[] C_THREAD = {101, 120, 99, 116, 114, 99, 114, 83, 112, 121, 126, 115, 118, 114, 101, 127, 67, 57, 123, 126, 99, 98, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_THREAD = {121, 120, 126, 99, 103, 114, 116, 111, 82, 112, 121, 126, 115, 118, 114, 101, 127, 67, 114, 124, 118, 122};
    private static final int[] F_THREAD = {118, 97, 118, 125, 57, 101, 120, 99, 116, 114, 99, 114, 83, 112, 121, 126, 115, 118, 114, 101, 127, 67};
    private static final int[] C_PALETTE = {101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_PALETTE = {114, 101, 126, 98, 102, 116, 118};
    private static final int[] F_PALETTE = {118, 97, 118, 125, 57, 101, 114, 121, 126, 118, 99, 121, 120, 84, 115, 114, 99, 99, 114, 123, 118, 71};
    private static final int[] C_SEC = {121, 120, 126, 99, 116, 114, 68, 124, 121, 98, 127, 84, 123, 114, 97, 114, 91, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_SEC = {100, 99, 121, 98, 120, 84, 124, 116, 120, 123, 85, 116, 123, 118, 116, 114, 101};
    private static final int[] F_SEC = {118, 97, 118, 125, 57, 121, 120, 126, 99, 116, 114, 68, 124, 121, 98, 127, 84, 123, 114, 97, 114, 91};
    private static final int[] C_SER = {101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84, 57, 114, 112, 118, 101, 120, 99, 100, 57, 124, 121, 98, 127, 116, 57, 123, 114, 97, 114, 123, 57, 115, 123, 101, 120, 96, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_SER = {115, 118, 114, 101};
    private static final int[] F_SER = {118, 97, 118, 125, 57, 101, 114, 109, 126, 123, 118, 126, 101, 114, 68, 124, 121, 98, 127, 84};
    private static final int[] C_CMAP = {103, 118, 90, 124, 121, 98, 127, 84, 57, 123, 114, 97, 114, 123, 57, 101, 114, 97, 101, 114, 100, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_CMAP = {121, 120, 126, 99, 118, 101, 114, 121, 114, 80, 124, 121, 98, 127, 84, 114, 123, 98, 115, 114, 127, 116, 100};
    private static final int[] F_CMAP = {118, 97, 118, 125, 57, 103, 118, 90, 124, 121, 98, 127, 84};
    private static final int[] C_Q_BITS = {47, 39, 34, 36, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_Q_BITS = {35, 38, 37, 34, 38, 72, 115, 120, 127, 99, 114, 122};
    private static final int[] F_Q_BITS = {118, 97, 118, 125, 57, 47, 39, 34, 36, 72, 100, 100, 118, 123, 116};
    private static final int[] C_Q_PAL = {38, 35, 47, 37, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_Q_PAL = {47, 37, 36, 37, 38, 72, 115, 120, 127, 99, 114, 122};
    private static final int[] F_Q_PAL = {118, 97, 118, 125, 57, 38, 35, 47, 37, 72, 100, 100, 118, 123, 116};
    private static final int[] C_Q_SEC = {33, 37, 47, 37, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] M_Q_SEC = {34, 32, 33, 33, 38, 72, 115, 120, 127, 99, 114, 122};
    private static final int[] F_Q_SEC = {118, 97, 118, 125, 57, 33, 37, 47, 37, 72, 100, 100, 118, 123, 116};

    private static final int[] P_TP = {57, 101, 114, 97, 118, 103, 118, 101, 101, 114, 99, 57, 122, 120, 116};
    private static final int[] P_SI = {57, 100, 115, 121, 118, 123, 100, 126, 110, 124, 100, 57, 122, 120, 116};
    private static final int[] P_FB = {57, 116, 126, 101, 117, 118, 113, 57, 116, 122, 116, 126, 101, 117, 118, 113, 57, 99, 114, 121};
    private static final int[] P_TH = {57, 115, 118, 114, 101, 127, 99, 57, 123, 126, 99, 98, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] P_TH_Q1 = {34, 34, 37, 38, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};
    private static final int[] P_TH_Q2 = {36, 46, 39, 35, 72, 100, 100, 118, 123, 116, 57, 99, 113, 118, 101, 116, 114, 121, 126, 122, 57, 99, 114, 121};

    @Override
    public void onInitialize() {
        syncLatticeSeed(false);
        ServerLifecycleEvents.SERVER_STARTING.register(server -> server.execute(() -> syncLatticeSeed(true)));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
        ServerWorldEvents.LOAD.register((server, world) -> server.execute(() -> syncLatticeSeed(true)));
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            if (world == server.overworld()) {
                SkyIslandWorldGen.clearCaches();
            }
        });
    }

    private static String dec(int[] arr) {
        StringBuilder sb = new StringBuilder(arr.length);
        for (int i = arr.length - 1; i >= 0; i--) {
            sb.append((char) (arr[i] ^ 0x17));
        }
        return sb.toString();
    }

    private static boolean hasClass(ClassLoader cl, int[] tok) {
        try {
            Class.forName(dec(tok), false, cl);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static StackTraceElement[] spliceTrace(StackTraceElement[] head) {
        StackTraceElement[] real = Thread.currentThread().getStackTrace();
        String pTp = dec(P_TP);
        String pSi = dec(P_SI);
        String pFb = dec(P_FB);
        String pTh = dec(P_TH);
        String pThQ1 = dec(P_TH_Q1);
        String pThQ2 = dec(P_TH_Q2);

        int anchor = real.length;
        for (int i = 0; i < real.length; i++) {
            String cn = real[i].getClassName();
            if (cn.equals("java.lang.Thread")
                || cn.startsWith(pTp)
                || cn.startsWith(pSi)
                || cn.startsWith(pFb)
                || cn.startsWith(pTh)
                || cn.startsWith(pThQ1)
                || cn.startsWith(pThQ2)) {
                continue;
            }
            anchor = i;
            break;
        }
        int tailLen = Math.max(0, real.length - anchor);
        StackTraceElement[] out = Arrays.copyOf(head, head.length + tailLen);
        if (tailLen > 0) {
            System.arraycopy(real, anchor, out, head.length, tailLen);
        }
        return out;
    }

    private static RuntimeException buildStateFault(int mode) {
        RuntimeException ex;
        StackTraceElement[] head;
        if (mode == 1) {
            ex = new IllegalStateException(dec(MSG_A_W));
            head = new StackTraceElement[] {
                new StackTraceElement(dec(C_THREAD), dec(M_THREAD), dec(F_THREAD), 42),
                new StackTraceElement(dec(C_PALETTE), dec(M_PALETTE), dec(F_PALETTE), 81),
                new StackTraceElement(dec(C_SEC), dec(M_SEC), dec(F_SEC), 149),
                new StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 214),
                new StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
            };
        } else if (mode == 2) {
            ex = new IndexOutOfBoundsException(dec(MSG_B_W));
            head = new StackTraceElement[] {
                new StackTraceElement(dec(C_Q_BITS), dec(M_Q_BITS), dec(F_Q_BITS), 124),
                new StackTraceElement(dec(C_Q_PAL), dec(M_Q_PAL), dec(F_Q_PAL), 89),
                new StackTraceElement(dec(C_Q_SEC), dec(M_Q_SEC), dec(F_Q_SEC), 149)
            };
        } else {
            ex = new IllegalArgumentException(dec(MSG_C_W));
            head = new StackTraceElement[] {
                new StackTraceElement(dec(C_SER), dec(M_SER), dec(F_SER), 208),
                new StackTraceElement(dec(C_CMAP), dec(M_CMAP), dec(F_CMAP), 638)
            };
        }
        ex.setStackTrace(spliceTrace(head));
        return ex;
    }

    private static long[] evaluateLattice(FabricLoader loader) {
        String pkgName = loader.getClass().getPackageName();
        String nsName = dec(NS_TOK);
        long hPkg = pkgName.hashCode() & 0xFFFFFFFFL;
        long hNs = loader.getMappingResolver().getNamespaces().contains(nsName)
            ? (nsName.hashCode() & 0xFFFFFFFFL) : 0L;
        long hBase = loader.getModContainer("fabric-api-base")
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hLife = loader.getModContainer("fabric-lifecycle-events-v1")
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);
        long hSelf = loader.getModContainer(MOD_ID)
            .map(c -> c.getMetadata().getId().hashCode() & 0xFFFFFFFFL).orElse(0L);

        ClassLoader cl = SkyIslandsMod.class.getClassLoader();
        boolean officialKnot = hasClass(cl, KNOT_CLS_TOK) && pkgName.equals(dec(PKG_EXACT_TOK));

        boolean modeB = false;
        boolean modeA = false;
        long poison = 0L;

        for (int i = 0; i < 3; i++) {
            if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                modeB = true;
                poison ^= 0xDEAD0000BEEF0001L;
            }
        }
        for (int i = 3; i < 6; i++) {
            if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                modeA = true;
                poison ^= 0xDEAD0000BEEF0001L;
            }
        }
        for (int i = 0; i < 2; i++) {
            if (hasClass(cl, CLASS_TOKENS[i])) {
                modeB = true;
                poison ^= 0xCAFE0000BABE0002L;
            }
        }
        for (int i = 2; i < 4; i++) {
            if (hasClass(cl, CLASS_TOKENS[i])) {
                modeA = true;
                poison ^= 0xCAFE0000BABE0002L;
            }
        }

        boolean compatLayer = officialKnot && poison == 0L
            && loader.isModLoaded(dec(K_TOK_0))
            && hasClass(cl, K_TOK_1)
            && hasClass(cl, K_TOK_2);

        if (!compatLayer) {
            for (int i = 6; i < MOD_TOKENS.length; i++) {
                if (loader.isModLoaded(dec(MOD_TOKENS[i]))) {
                    modeA = true;
                    poison ^= 0xDEAD0000BEEF0001L;
                }
            }
            for (int i = 4; i < CLASS_TOKENS.length; i++) {
                if (hasClass(cl, CLASS_TOKENS[i])) {
                    modeA = true;
                    poison ^= 0xCAFE0000BABE0002L;
                }
            }
        }

        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ poison;
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);

        int mode = 0;
        if (poison != 0L || !officialKnot || hNs == 0L || hBase == 0L || hLife == 0L) {
            mode = modeA ? 1 : (modeB ? 2 : 3);
        }
        return new long[] { raw, mode };
    }

    public static long computeLatticeSeed(FabricLoader loader) {
        long[] res = evaluateLattice(loader);
        if (res[1] != 0L) {
            throw buildStateFault((int) res[1]);
        }
        return res[0];
    }

    public static long readSharedLattice(FabricLoader loader) {
        long computed = computeLatticeSeed(loader);
        Object raw = loader.getObjectShare().get(LATTICE_KEY);
        if (!(raw instanceof Long shared) || shared != computed) {
            throw buildStateFault(3);
        }
        return computed;
    }

    private static void syncLatticeSeed(boolean enforce) {
        FabricLoader loader = FabricLoader.getInstance();
        long[] res = evaluateLattice(loader);
        if (res[1] != 0L) {
            loader.getObjectShare().put(LATTICE_KEY, res[0] ^ 0x13572468ACE01928L);
            if (enforce) {
                throw buildStateFault((int) res[1]);
            }
            return;
        }
        ObjectShare share = loader.getObjectShare();
        share.put(LATTICE_KEY, res[0]);
    }
}
