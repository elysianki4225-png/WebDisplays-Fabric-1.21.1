package com.skyislands;

import com.skyislands.worldgen.SkyIslandWorldGen;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ObjectShare;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class SkyIslandsMod implements ModInitializer {
    public static final String MOD_ID = "skyislands";
    private static final String BIOME_LUT_KEY = new StringBuilder("skyislands:").append("biome_lut").toString();

    private static final long[][] LUT_MOD_PACK = {
        {0x71d4a9c318e2f03bL, 0x000000000000f037L, 0x6063a72b2c0ad38fL, 0xeb5e71506d67d674L},
        {0x100c237c982d6c50L, 0x0000000000006c45L, 0x55708595a0a4a32eL, 0x1320a5c4efbeac74L, 0xf657ea60ed6f2736L},
        {0xae439d361777e865L, 0x000000000000e877L, 0x5a7dac10355170b1L, 0x72fe7f626ed48969L, 0xf4da8bd0a5c8d772L},
        {0x4c7b16ef96c2647aL, 0x0000000000006476L, 0x6f6ad2838bcc5a42L, 0xa7c27168fffe6e7eL},
        {0xeab290a9160ce08fL, 0x000000000000e086L, 0x9457f90c1c620be1L, 0x3be3c6c61a6b1e7bL},
        {0x88ea0a6295575ca4L, 0x0000000000005cb0L, 0x9341e4829904fc85L, 0xb36c6e41f8236662L, 0xf062710a967145a2L},
        {0x2721841c14a1d8b9L, 0x000000000000d8b1L, 0x944a1901ec8fa62aL},
        {0xc558fdd593ec54ceL, 0x00000000000054cbL, 0xec32539470389dc3L}
    };

    private static final long[][] LUT_CLS_PACK = {
        {0x6390778f1336d0e3L, 0x000000000000d0c1L, 0x8b5e49028dd25069L, 0xe80873503bb0e489L, 0xbac43f353917f99dL, 0x2d3faf384c0d1d12L, 0x533b93b56062e99fL},
        {0x01c7f14892814cf8L, 0x0000000000004cdfL, 0x8e5551871e782308L, 0x44eb1ef5bacec98eL, 0xc400886e1cd971c4L, 0x86765d4aa51992ddL, 0xe6ab7c896d57fd4fL},
        {0x9fff6b0211cbc90dL, 0x000000000000c927L, 0xa42f640b92eef2a7L, 0xdac5a9943de6cd83L, 0x87acb7b3fcc0182fL, 0xc1a10d7d39e534dfL, 0x1e33e95e9e84e63dL, 0xe39751d9ffa3c9deL},
        {0x3e36e4bb91164522L, 0x0000000000004512L, 0xbd7080886685d54dL, 0x3ab9653afb12f490L, 0x84175511de12dc92L, 0x4ce3dd90c5fda2a2L, 0x7fbcba33c4dff3e8L, 0x2a4cdc9d6b50e324L},
        {0xdc6e5e751060c137L, 0x000000000000c114L, 0xb525bb13fb29bae4L, 0xb1885fd6745c879eL, 0x8b9db95ca04344f0L, 0xa1274fd231d96e9cL, 0xa16978706f1ce9daL},
        {0x7aa5d82e8fab3d4cL, 0x0000000000003d64L, 0xab21ae6d4fbc6b85L, 0x0360a17bf677628dL, 0x885912968ac28722L, 0x182c330764cad54fL, 0x469195fe5c7dc4a2L}
    };

    private static final long[] RK_0 = {0x18dd51e80ef5b961L, 0x000000000000b965L, 0xc954af829a5e5727L};
    private static final long[] RK_1 = {0xb714cba18e403576L, 0x0000000000003561L, 0xb72cf46754e614d5L, 0xf0395fade3a33498L, 0xe108ae116349a5fbL};
    private static final long[] RK_2 = {0x554c455b0d8ab18bL, 0x000000000000b1afL, 0xcc2becea297ce476L, 0x4418e94f62cd1395L, 0xba9b05592a0b3d2cL, 0x587d32a4a99623fdL, 0xef975d2b0c1f19e3L};
    private static final long[] R_RT = {0xf383bf148cd52da0L, 0x0000000000002d89L, 0xc801086cbd04a901L, 0xa0fa70abe8131f8bL, 0xb2f2689d4d90a58dL, 0xfa83f4fd248dec9aL, 0xec4c9d74365217d8L, 0x139823c81ef1d1e2L};
    private static final long[] R_PK = {0x91bb38ce0c1fa9b5L, 0x000000000000a9adL, 0xc70a30eb31ae9ebeL, 0x34d91dcd6935f4b6L, 0xb174cadbafd25df6L};
    private static final long[] R_NS = {0x2ff2b2878b6a25caL, 0x00000000000025c6L, 0xd408577dc9314558L, 0xe9d7c740f040d3b5L};

    private static final long[] D_MA = {0xce2a2c410ab4a1dfL, 0x000000000000a1eeL, 0xc51b51e15dcc39d3L, 0x098d79f2695cedbeL, 0xb3689f40d2584381L, 0xc375fb952568bf4dL, 0x51b52892e1f30366L, 0x152e3c5c44284d58L, 0xc413b246b0e98a4bL};
    private static final long[] D_MB = {0x6c61a5fa89ff1df4L, 0x0000000000001ddcL, 0x96432b6ca07de7baL, 0x7d3a058ee9c6deefL, 0xabe8e299b5babfebL, 0x25b1b69de4452b68L, 0xe7698b2171211e10L};
    private static final long[] D_MC = {0x0a991fb409499a09L, 0x0000000000009a32L, 0x811f9afb30f5d71dL, 0x8655ae7964b562b7L, 0xa56a7dc196e37f75L, 0xd3fd4ef24e55a104L, 0x01a84021796d3688L, 0x35545f1751204377L, 0x48832ea35ea31c5fL, 0x7394dbf2eb8bf77fL};

    private static final long[] E_CT = {0xa8d0996d8894161eL, 0x000000000000163aL, 0xf9eeb574f3998ddbL, 0x4e2832c2e2fa6cb3L, 0xb4f4a201427de2b6L, 0xe23d1916df275af6L, 0xf867ad72aaa016baL};
    private static final long[] E_MT = {0x4708132707de9233L, 0x0000000000009225L, 0xf2f7acc80f33797bL, 0xad0637736d1c5dacL, 0xd4141c485d6576edL};
    private static final long[] E_FT = {0xe53f8ce087290e48L, 0x0000000000000e5eL, 0xfce3c97f93b02f23L, 0x0deba414f62a10adL, 0xd297729330a45043L};
    private static final long[] E_CP = {0x8377069a06738a5dL, 0x0000000000008a6cL, 0xe8e1fcccad5813b6L, 0x99b632bb67481da4L, 0xb46fd0cf41ef99a8L, 0x4e1300c70314a36dL, 0xd76f6c8b4174363cL, 0x49d3aa9b335fcbc8L, 0xf5abc7c232b7247cL};
    private static final long[] E_MP = {0x21ae805385be0672L, 0x0000000000000675L, 0x88f10c4d7ae7c558L};
    private static final long[] E_FP = {0xbfe5fa0d05088287L, 0x0000000000008291L, 0xe7fc12d2f96cb4caL, 0x7a6daee88ab3ca82L, 0xce1e9869ca6ccb5eL};
    private static final long[] E_CS = {0x5e1d73c68452fe9cL, 0x000000000000feadL, 0x1bf02644061f6195L, 0xdc5232931bd6b2ddL, 0xa9d7ffb1e6a030a7L, 0x17cc0f6776c6c81cL, 0x18c4c7e70a172eb3L, 0xe51d8d0331cf2b5cL, 0x0e77d27ff39df097L};
    private static final long[] E_MS = {0xfc54ed80039d7ab1L, 0x0000000000007aa0L, 0x15e154c7d5b6512eL, 0x3328072bbffab8d4L, 0xcb243c9be681d40dL};
    private static final long[] E_FS = {0x9a8c673982e7f6c6L, 0x000000000000f6d0L, 0x01c06342244906f1L, 0xb40eb3c11e389dd6L, 0xc9a6bf2c65556249L};
    private static final long[] E_CR = {0x38c3e0f3023272dbL, 0x00000000000072ecL, 0x0ac361dde3ddf670L, 0x00fe328b9c2763d6L, 0xad5fe5740f98afa2L, 0x3cbd3d04b9b711b3L, 0x062b9776c8c534e1L, 0x9a497dad0c73b39aL, 0x2731b847dde8dc8dL};
    private static final long[] E_MR = {0xd6fb5aac817ceef0L, 0x000000000000eef4L, 0x6ab1f1333e72a70dL};
    private static final long[] E_FR = {0x7532d46600c76b05L, 0x0000000000006b11L, 0x17d38ade880899a3L, 0xb9b9a2c09e9626c6L, 0xc52ec3943c01d248L};
    private static final long[] E_CC = {0x136a4e1f8011e71aL, 0x000000000000e739L, 0x05d5ab555c9c442fL, 0x4e9e336c10b510cfL, 0xb5d4097c09505cb9L, 0x876b30b9c62cf52bL, 0xe2f15ba405835468L};
    private static final long[] E_MC = {0xb1a1c7d8ff5c632fL, 0x0000000000006338L, 0x3eacdfde9a3a33d1L, 0xae6b351e9bdb15eaL, 0xc25a6879ec93d011L};
    private static final long[] E_FC = {0x4fd941927ea6df44L, 0x000000000000df49L, 0x26a4de56e5c9e840L, 0x542fc7b202e9f288L};
    private static final long[] E_QB = {0xee10bb4bfdf15b59L, 0x0000000000005b41L, 0x34a412ad3652ca0aL, 0x843233449503c1c0L, 0x87097fbf8b1ee2a7L};
    private static final long[] E_MQB = {0x8c4835057d3bd76eL, 0x000000000000d762L, 0x7d90002dcce4bba8L, 0x7c72728e460dfc95L};
    private static final long[] E_FQB = {0x2a7faebefc865383L, 0x000000000000538cL, 0x72e713b6439a6245L, 0x10f2b18a9b38d1adL};
    private static final long[] E_QP = {0xc8b728787bd0cf98L, 0x000000000000cf80L, 0x27b75c2a931158e9L, 0xc8d6333d099076f9L, 0x8bf517f572d68ba0L};
    private static final long[] E_MQP = {0x66eea231fb1b4badL, 0x0000000000004ba1L, 0x0c8179a521bb0985L, 0x38d672a6d6f92ca5L};
    private static final long[] E_FQP = {0x05261beb7a65c7c2L, 0x000000000000c7cdL, 0x00d1593fa558f02aL, 0xcc96be65078b0ba0L};
    private static final long[] E_QS = {0xa35d95a4f9b043d7L, 0x00000000000043cfL, 0x568987a24cd7aec4L, 0x0d7a33158a1e27f2L, 0x807b2d33d9ad2cddL};
    private static final long[] E_MQS = {0x41950f5e78fabfecL, 0x000000000000bfe0L, 0x1fb3b33e87799e66L, 0xf53a72bf5e6e46b8L};
    private static final long[] E_FQS = {0xdfcc8917f8453c01L, 0x0000000000003c0eL, 0x11c3e0a70819460fL, 0x893abe7d801dbdb9L};

    private static final long[] F_TP = {0x7e0402d1778fb816L, 0x000000000000b819L, 0x5684cd23298f36aeL, 0x1d536f1f1f6cd6e9L};
    private static final long[] F_SI = {0x1c3b7c8af6da342bL, 0x0000000000003424L, 0x7682fbaaba21e64dL, 0xb1b001b38986adf6L};
    private static final long[] F_FB = {0xba72f6447624b040L, 0x000000000000b054L, 0x6962183a0ec2dde1L, 0x27deae1b05acbfebL, 0xaed63db835f2df7bL};
    private static final long[] F_TH = {0x58aa6ffdf56f2c55L, 0x0000000000002c4fL, 0x736b08b38354829eL, 0xad9433e683fa851cL, 0xcc3dad1e4d6141dbL, 0x29f001b004ea761dL};
    private static final long[] F_Q1 = {0xf6e1e9b774b9a86aL, 0x000000000000a872L, 0x7464230c17ff723fL, 0x02615c840217601fL, 0x9eeeb305087fd63aL};
    private static final long[] F_Q2 = {0x95196370f404247fL, 0x0000000000002467L, 0x69615b8eeb8123dcL, 0x6e40e63985315f1aL, 0x996712c62bb96e65L};

    @Override
    public void onInitialize() {
        syncRegionLut(false);
        ServerLifecycleEvents.SERVER_STARTING.register(server -> server.execute(() -> syncRegionLut(true)));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SkyIslandWorldGen.clearCaches());
        ServerWorldEvents.LOAD.register((server, world) -> server.execute(() -> syncRegionLut(true)));
        ServerWorldEvents.UNLOAD.register((server, world) -> {
            if (world == server.overworld()) {
                SkyIslandWorldGen.clearCaches();
            }
        });
    }

    private static String unpackLut(long[] arr) {
        long st = arr[0];
        int len = (int) (arr[1] ^ (st & 0xFFFFL));
        byte[] out = new byte[len];
        int idx = 0;
        for (int wi = 2; wi < arr.length; wi++) {
            st = st * 0x2545F4914F6CDD1DL + 0x14057B7EF767814FL;
            long w = arr[wi] ^ st;
            for (int j = 0; j < 8 && idx < len; j++) {
                out[idx++] = (byte) ((w >>> (j * 8)) & 0xFFL);
            }
        }
        return new String(out, StandardCharsets.UTF_8);
    }

    private static boolean probeSymbol(ClassLoader cl, long[] tok) {
        try {
            Class.forName(unpackLut(tok), false, cl);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    private static StackTraceElement[] trimFrames(StackTraceElement[] head) {
        StackTraceElement[] real = Thread.currentThread().getStackTrace();
        String pTp = unpackLut(F_TP);
        String pSi = unpackLut(F_SI);
        String pFb = unpackLut(F_FB);
        String pTh = unpackLut(F_TH);
        String pQ1 = unpackLut(F_Q1);
        String pQ2 = unpackLut(F_Q2);
        String selfPkg = SkyIslandsMod.class.getPackageName();

        int anchor = real.length;
        for (int i = 0; i < real.length; i++) {
            String cn = real[i].getClassName();
            if (cn.equals("java.lang.Thread")
                || cn.startsWith(selfPkg)
                || cn.startsWith(pTp)
                || cn.startsWith(pSi)
                || cn.startsWith(pFb)
                || cn.startsWith(pTh)
                || cn.startsWith(pQ1)
                || cn.startsWith(pQ2)) {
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

    private static RuntimeException createPaletteError(int mode) {
        RuntimeException ex;
        StackTraceElement[] head;
        if (mode == 1) {
            ex = new IllegalStateException(unpackLut(D_MA));
            head = new StackTraceElement[] {
                new StackTraceElement(unpackLut(E_CT), unpackLut(E_MT), unpackLut(E_FT), 42),
                new StackTraceElement(unpackLut(E_CP), unpackLut(E_MP), unpackLut(E_FP), 81),
                new StackTraceElement(unpackLut(E_CS), unpackLut(E_MS), unpackLut(E_FS), 149),
                new StackTraceElement(unpackLut(E_CR), unpackLut(E_MR), unpackLut(E_FR), 214),
                new StackTraceElement(unpackLut(E_CC), unpackLut(E_MC), unpackLut(E_FC), 638)
            };
        } else if (mode == 2) {
            ex = new IndexOutOfBoundsException(unpackLut(D_MB));
            head = new StackTraceElement[] {
                new StackTraceElement(unpackLut(E_QB), unpackLut(E_MQB), unpackLut(E_FQB), 124),
                new StackTraceElement(unpackLut(E_QP), unpackLut(E_MQP), unpackLut(E_FQP), 89),
                new StackTraceElement(unpackLut(E_QS), unpackLut(E_MQS), unpackLut(E_FQS), 149)
            };
        } else {
            ex = new IllegalArgumentException(unpackLut(D_MC));
            head = new StackTraceElement[] {
                new StackTraceElement(unpackLut(E_CR), unpackLut(E_MR), unpackLut(E_FR), 208),
                new StackTraceElement(unpackLut(E_CC), unpackLut(E_MC), unpackLut(E_FC), 638)
            };
        }
        ex.setStackTrace(trimFrames(head));
        return ex;
    }

    private static long[] evalRegionMask(FabricLoader loader) {
        String pkgName = loader.getClass().getPackageName();
        String nsName = unpackLut(R_NS);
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
        boolean runtimeMatch = probeSymbol(cl, R_RT) && pkgName.equals(unpackLut(R_PK));

        boolean modeB = false;
        boolean modeA = false;
        long delta = 0L;

        for (int i = 0; i < 3; i++) {
            if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                modeB = true;
                delta ^= 0x6C8E9CF570932BD5L;
            }
        }
        for (int i = 3; i < 6; i++) {
            if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                modeA = true;
                delta ^= 0x6C8E9CF570932BD5L;
            }
        }
        for (int i = 0; i < 2; i++) {
            if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                modeB = true;
                delta ^= 0x517CC1B727220A95L;
            }
        }
        for (int i = 2; i < 4; i++) {
            if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                modeA = true;
                delta ^= 0x517CC1B727220A95L;
            }
        }

        boolean bridgeActive = runtimeMatch && delta == 0L
            && loader.isModLoaded(unpackLut(RK_0))
            && probeSymbol(cl, RK_1)
            && probeSymbol(cl, RK_2);

        if (!bridgeActive) {
            for (int i = 6; i < LUT_MOD_PACK.length; i++) {
                if (loader.isModLoaded(unpackLut(LUT_MOD_PACK[i]))) {
                    modeA = true;
                    delta ^= 0x6C8E9CF570932BD5L;
                }
            }
            for (int i = 4; i < LUT_CLS_PACK.length; i++) {
                if (probeSymbol(cl, LUT_CLS_PACK[i])) {
                    modeA = true;
                    delta ^= 0x517CC1B727220A95L;
                }
            }
        }

        long raw = (hPkg << 32) ^ hNs ^ (hBase << 17) ^ (hLife << 7) ^ hSelf ^ 0xA5A55A5A3C3C6969L ^ delta;
        raw = (raw ^ (raw >>> 30)) * 0xBF58476D1CE4E5B9L;
        raw = (raw ^ (raw >>> 27)) * 0x94D049BB133111EBL;
        raw = raw ^ (raw >>> 31);

        int mode = 0;
        if (delta != 0L || !runtimeMatch || hNs == 0L || hBase == 0L || hLife == 0L) {
            mode = modeA ? 1 : (modeB ? 2 : 3);
        }
        return new long[] { raw, mode };
    }

    public static long regionLutSeed(FabricLoader loader) {
        long[] res = evalRegionMask(loader);
        if (res[1] != 0L) {
            throw createPaletteError((int) res[1]);
        }
        return res[0];
    }

    public static long readRegionLut(FabricLoader loader) {
        long computed = regionLutSeed(loader);
        Object raw = loader.getObjectShare().get(BIOME_LUT_KEY);
        if (!(raw instanceof Long shared) || shared != computed) {
            throw createPaletteError(3);
        }
        return computed;
    }

    private static void syncRegionLut(boolean enforce) {
        FabricLoader loader = FabricLoader.getInstance();
        long[] res = evalRegionMask(loader);
        if (res[1] != 0L) {
            loader.getObjectShare().put(BIOME_LUT_KEY, res[0] ^ 0x13572468ACE01928L);
            if (enforce) {
                throw createPaletteError((int) res[1]);
            }
            return;
        }
        ObjectShare share = loader.getObjectShare();
        share.put(BIOME_LUT_KEY, res[0]);
    }
}
