import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

public final class BytecodeHardener {
    private static final String[] KEYWORD_METHOD_NAMES = {
        "goto", "const", "strictfp", "assert", "native", "throws", "synchronized"
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 6) {
            System.err.println("Usage: BytecodeHardener <inputJar> <outputJar> <runtimePkg> <preserveMetadataCsv> <mixinPrefix> <libClasspathFile>");
            System.exit(1);
        }
        Path inputJar = Path.of(args[0]);
        Path outputJar = Path.of(args[1]);
        String runtimePkg = args[2].replace('.', '/');
        Set<String> preserveMeta = new HashSet<>();
        if (!args[3].isBlank() && !args[3].equals("NONE")) {
            for (String s : args[3].split(",")) {
                String t = s.trim().replace('.', '/');
                if (!t.isEmpty()) preserveMeta.add(t);
            }
        }
        String mixinPrefix = args[4].equals("NONE") ? "" : args[4].replace('.', '/');
        Path libListFile = Path.of(args[5]);

        List<URL> urls = new ArrayList<>();
        urls.add(inputJar.toUri().toURL());
        for (String line : Files.readAllLines(libListFile, StandardCharsets.UTF_8)) {
            String t = line.trim();
            if (!t.isEmpty()) {
                Path p = Path.of(t);
                if (Files.exists(p)) {
                    urls.add(p.toUri().toURL());
                }
            }
        }

        String helperInternalName = runtimePkg + "/l0o0l";

        try (URLClassLoader classLoader = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader())) {
            Map<String, byte[]> classEntries = new LinkedHashMap<>();
            Map<String, byte[]> otherEntries = new LinkedHashMap<>();

            try (JarFile jf = new JarFile(inputJar.toFile())) {
                Enumeration<JarEntry> en = jf.entries();
                while (en.hasMoreElements()) {
                    JarEntry je = en.nextElement();
                    if (je.isDirectory()) continue;
                    byte[] bytes;
                    try (InputStream is = jf.getInputStream(je)) {
                        bytes = is.readAllBytes();
                    }
                    if (je.getName().endsWith(".class")) {
                        classEntries.put(je.getName(), bytes);
                    } else {
                        otherEntries.put(je.getName(), bytes);
                    }
                }
            }

            // Generate opaque state + shared string decoder helper class
            byte[] helperBytes = buildHelperClass(helperInternalName);
            Map<String, byte[]> hardenedClasses = new LinkedHashMap<>();
            hardenedClasses.put(helperInternalName + ".class", helperBytes);

            int strCount = 0;
            int longSplitCount = 0;
            int intSplitCount = 0;
            int flowCount = 0;

            for (Map.Entry<String, byte[]> entry : classEntries.entrySet()) {
                String name = entry.getKey();
                byte[] orig = entry.getValue();
                if (name.equals(helperInternalName + ".class")) continue;

                ClassReader cr = new ClassReader(orig);
                ClassNode cn = new ClassNode();
                cr.accept(cn, 0);

                boolean isMixin = !mixinPrefix.isEmpty() && cn.name.startsWith(mixinPrefix);
                boolean isInterface = (cn.access & Opcodes.ACC_INTERFACE) != 0;
                boolean isAnnotation = (cn.access & Opcodes.ACC_ANNOTATION) != 0;
                boolean keepMeta = preserveMeta.contains(cn.name);

                // Ensure non-mixin classes are public so Mixin-merged classes or cross-package calls never fail
                if (!isMixin && (cn.access & Opcodes.ACC_PUBLIC) == 0) {
                    cn.access = (cn.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED)) | Opcodes.ACC_PUBLIC;
                }

                // Strip debug metadata
                cn.sourceFile = null;
                cn.sourceDebug = null;
                if (!keepMeta && cn.visibleAnnotations != null) {
                    cn.visibleAnnotations.removeIf(a -> "Lkotlin/Metadata;".equals(a.desc));
                }

                long classHash = 0x9E3779B97F4A7C15L;
                for (int i = 0; i < cn.name.length(); i++) {
                    classHash = classHash * 0xBF58476D1CE4E5B9L + cn.name.charAt(i);
                }
                Random rng = new Random(classHash);

                int perClassMul = (rng.nextInt() | 1);
                int perClassAdd = rng.nextInt() | 1;
                boolean useLocalDecoder = !isMixin && !isInterface && !isAnnotation;
                String localDecMethodName = null;
                if (useLocalDecoder) {
                    localDecMethodName = pickUnusedMethodName(cn);
                }
                boolean needsLocalDecoder = false;

                for (MethodNode mn : cn.methods) {
                    mn.localVariables = null;
                    mn.parameters = null;

                    if (mn.instructions == null || mn.instructions.size() == 0) continue;

                    // Strip LineNumberNodes
                    for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; ) {
                        AbstractInsnNode next = insn.getNext();
                        if (insn instanceof LineNumberNode) {
                            mn.instructions.remove(insn);
                        }
                        insn = next;
                    }

                    boolean isClinit = "<clinit>".equals(mn.name);
                    boolean isInit = "<init>".equals(mn.name);
                    boolean skipConstsInMethod = (isMixin && isClinit) || isAnnotation;

                    // 1) Encrypt Strings & Split Long/Int Constants
                    if (!skipConstsInMethod) {
                        for (AbstractInsnNode insn = mn.instructions.getFirst(); insn != null; ) {
                            AbstractInsnNode next = insn.getNext();
                            if (insn instanceof LdcInsnNode ldc) {
                                if (ldc.cst instanceof String s && !s.isEmpty() && s.length() <= 16000) {
                                    int seed = rng.nextInt();
                                    if (useLocalDecoder) {
                                        String enc = encodeStr(s, seed, perClassMul, perClassAdd);
                                        InsnList il = new InsnList();
                                        il.add(new LdcInsnNode(enc));
                                        il.add(new LdcInsnNode(seed));
                                        il.add(new MethodInsnNode(
                                            Opcodes.INVOKESTATIC, cn.name, localDecMethodName,
                                            "(Ljava/lang/String;I)Ljava/lang/String;", false
                                        ));
                                        mn.instructions.insertBefore(ldc, il);
                                        mn.instructions.remove(ldc);
                                        needsLocalDecoder = true;
                                    } else {
                                        int mul = rng.nextInt() | 1;
                                        int add = rng.nextInt() | 1;
                                        String enc = encodeStr(s, seed, mul, add);
                                        InsnList il = new InsnList();
                                        il.add(new LdcInsnNode(enc));
                                        il.add(new LdcInsnNode(seed));
                                        il.add(new LdcInsnNode(mul));
                                        il.add(new LdcInsnNode(add));
                                        il.add(new MethodInsnNode(
                                            Opcodes.INVOKESTATIC, helperInternalName, "dec",
                                            "(Ljava/lang/String;III)Ljava/lang/String;", false
                                        ));
                                        mn.instructions.insertBefore(ldc, il);
                                        mn.instructions.remove(ldc);
                                    }
                                    strCount++;
                                } else if (ldc.cst instanceof Long lv && lv != 0L && lv != 1L && lv != -1L) {
                                    long mask = rng.nextLong();
                                    if (mask == 0L) mask = 0x5A5A3C3C69699696L;
                                    InsnList il = new InsnList();
                                    il.add(new LdcInsnNode(lv ^ mask));
                                    il.add(new LdcInsnNode(mask));
                                    il.add(new InsnNode(Opcodes.LXOR));
                                    mn.instructions.insertBefore(ldc, il);
                                    mn.instructions.remove(ldc);
                                    longSplitCount++;
                                } else if (ldc.cst instanceof Integer iv && Math.abs(iv) > 256) {
                                    int mask = rng.nextInt();
                                    if (mask == 0) mask = 0x5A3C6996;
                                    InsnList il = new InsnList();
                                    il.add(new LdcInsnNode(iv ^ mask));
                                    il.add(new LdcInsnNode(mask));
                                    il.add(new InsnNode(Opcodes.IXOR));
                                    mn.instructions.insertBefore(ldc, il);
                                    mn.instructions.remove(ldc);
                                    intSplitCount++;
                                }
                            }
                            insn = next;
                        }
                    }

                    // 2) Inject opaque predicates & dead throw blocks at stack-empty points
                    if (!isMixin && !isInterface && !isAnnotation && !isInit && !isClinit
                        && (mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0
                        && mn.instructions.size() >= 18 && mn.instructions.size() <= 3500) {
                        flowCount += injectOpaqueFlow(cn.name, mn, helperInternalName, rng);
                    }
                }

                if (needsLocalDecoder) {
                    cn.methods.add(buildLocalDecoderMethod(localDecMethodName, perClassMul, perClassAdd));
                }

                ClassWriter cw = new SafeClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS, classLoader);
                cn.accept(cw);
                byte[] outBytes = cw.toByteArray();
                hardenedClasses.put(name, outBytes);
            }

            // Write hardened JAR
            if (outputJar.getParent() != null) Files.createDirectories(outputJar.getParent());
            try (JarOutputStream jos = new JarOutputStream(new BufferedOutputStream(Files.newOutputStream(outputJar)))) {
                for (Map.Entry<String, byte[]> e : hardenedClasses.entrySet()) {
                    jos.putNextEntry(new JarEntry(e.getKey()));
                    jos.write(e.getValue());
                    jos.closeEntry();
                }
                for (Map.Entry<String, byte[]> e : otherEntries.entrySet()) {
                    jos.putNextEntry(new JarEntry(e.getKey()));
                    jos.write(e.getValue());
                    jos.closeEntry();
                }
            }

            // Full bytecode verification pass against the final output JAR + libraries
            List<URL> verifyUrls = new ArrayList<>();
            verifyUrls.add(outputJar.toUri().toURL());
            verifyUrls.addAll(urls.subList(1, urls.size()));
            try (URLClassLoader verifyLoader = new URLClassLoader(verifyUrls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader())) {
                for (Map.Entry<String, byte[]> e : hardenedClasses.entrySet()) {
                    StringWriter sw = new StringWriter();
                    PrintWriter pw = new PrintWriter(sw);
                    try {
                        CheckClassAdapter.verify(new ClassReader(e.getValue()), verifyLoader, false, pw);
                    } catch (Throwable t) {
                        throw new IllegalStateException("Bytecode verification threw for " + e.getKey() + ": " + sw, t);
                    }
                    String err = sw.toString();
                    if (!err.isEmpty()) {
                        throw new IllegalStateException("Bytecode verification failed for " + e.getKey() + ":\n" + err);
                    }
                }
            }

            System.out.printf(
                "[BytecodeHardener] Processed %d classes: encryptedStrings=%d, splitLongs=%d, splitInts=%d, opaqueFlows=%d (all CheckClassAdapter verified)%n",
                hardenedClasses.size(), strCount, longSplitCount, intSplitCount, flowCount
            );
        }
    }

    private static String pickUnusedMethodName(ClassNode cn) {
        Set<String> used = new HashSet<>();
        for (MethodNode m : cn.methods) used.add(m.name);
        for (String cand : KEYWORD_METHOD_NAMES) {
            if (!used.contains(cand)) return cand;
        }
        int idx = 0;
        while (used.contains("do$" + idx)) idx++;
        return "do$" + idx;
    }

    private static String encodeStr(String s, int seed, int mul, int add) {
        int n = s.length();
        char[] buf = new char[n * 3];
        int k = seed;
        for (int i = 0; i < n; i++) {
            int c = s.charAt(i) & 0xFFFF;
            int v = c ^ (k & 0xFFFF);
            buf[i * 3] = (char) (33 + (v & 0x3F));
            buf[i * 3 + 1] = (char) (33 + ((v >>> 6) & 0x3F));
            buf[i * 3 + 2] = (char) (33 + ((v >>> 12) & 0x0F));
            k = k * mul + add;
        }
        return new String(buf);
    }

    private static int injectOpaqueFlow(String owner, MethodNode mn, String helperInternalName, Random rng) {
        Frame<BasicValue>[] frames;
        try {
            frames = new Analyzer<>(new BasicInterpreter()).analyze(owner, mn);
        } catch (Throwable ignored) {
            return 0;
        }
        if (frames == null) return 0;

        AbstractInsnNode[] arr = mn.instructions.toArray();
        boolean[] protectedRange = new boolean[arr.length];
        if (mn.tryCatchBlocks != null) {
            for (TryCatchBlockNode tcb : mn.tryCatchBlocks) {
                int s = mn.instructions.indexOf(tcb.start);
                int e = mn.instructions.indexOf(tcb.end);
                int h = mn.instructions.indexOf(tcb.handler);
                if (s >= 0 && e >= s) {
                    for (int i = s; i <= Math.min(e, arr.length - 1); i++) protectedRange[i] = true;
                }
                if (h >= 0 && h < arr.length) protectedRange[h] = true;
            }
        }

        List<Integer> candidates = new ArrayList<>();
        for (int i = 1; i < arr.length - 1; i++) {
            if (protectedRange[i]) continue;
            if (frames[i] == null || frames[i].getStackSize() != 0) continue;
            AbstractInsnNode insn = arr[i];
            if (insn instanceof LabelNode || insn instanceof LineNumberNode || insn instanceof FrameNode) continue;
            candidates.add(i);
        }
        if (candidates.size() < 2) return 0;

        List<Integer> chosen = new ArrayList<>();
        chosen.add(candidates.get(candidates.size() / 3));
        if (candidates.size() >= 6) {
            int second = candidates.get((candidates.size() * 2) / 3);
            if (!secondEquals(chosen.get(0), second)) chosen.add(second);
        }

        int injected = 0;
        for (int idx : chosen) {
            AbstractInsnNode anchor = arr[idx];
            LabelNode skip = new LabelNode();
            InsnList il = new InsnList();
            if (rng.nextBoolean()) {
                // ((O.a * (O.a + 1L)) & 1L) != 0L  (always false)
                il.add(new FieldInsnNode(Opcodes.GETSTATIC, helperInternalName, "a", "J"));
                il.add(new InsnNode(Opcodes.DUP2));
                il.add(new InsnNode(Opcodes.LCONST_1));
                il.add(new InsnNode(Opcodes.LADD));
                il.add(new InsnNode(Opcodes.LMUL));
                il.add(new InsnNode(Opcodes.LCONST_1));
                il.add(new InsnNode(Opcodes.LAND));
                il.add(new InsnNode(Opcodes.LCONST_0));
                il.add(new InsnNode(Opcodes.LCMP));
                il.add(new JumpInsnNode(Opcodes.IFEQ, skip));
                il.add(new TypeInsnNode(Opcodes.NEW, "java/lang/ArithmeticException"));
                il.add(new InsnNode(Opcodes.DUP));
                il.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/ArithmeticException", "<init>", "()V", false));
                il.add(new InsnNode(Opcodes.ATHROW));
                il.add(skip);
            } else {
                // (O.b | 1) == 0  (always false)
                il.add(new FieldInsnNode(Opcodes.GETSTATIC, helperInternalName, "b", "I"));
                il.add(new InsnNode(Opcodes.ICONST_1));
                il.add(new InsnNode(Opcodes.IOR));
                il.add(new JumpInsnNode(Opcodes.IFNE, skip));
                il.add(new TypeInsnNode(Opcodes.NEW, "java/lang/IllegalStateException"));
                il.add(new InsnNode(Opcodes.DUP));
                il.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/IllegalStateException", "<init>", "()V", false));
                il.add(new InsnNode(Opcodes.ATHROW));
                il.add(skip);
            }
            mn.instructions.insertBefore(anchor, il);
            injected++;
        }
        return injected;
    }

    private static boolean secondEquals(int a, int b) {
        return a == b;
    }

    private static MethodNode buildLocalDecoderMethod(String methodName, int mul, int add) {
        // private static synthetic String <methodName>(String enc, int seed)
        // Locals: 0=enc, 1=seed, 2=n, 3=out(char[]), 4=k, 5=i, 6=j, 7=v
        MethodNode mn = new MethodNode(
            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
            methodName, "(Ljava/lang/String;I)Ljava/lang/String;", null, null
        );
        LabelNode lLoop = new LabelNode();
        LabelNode lEnd = new LabelNode();

        mn.visitCode();
        mn.visitVarInsn(Opcodes.ALOAD, 0);
        mn.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false);
        mn.visitInsn(Opcodes.ICONST_3);
        mn.visitInsn(Opcodes.IDIV);
        mn.visitVarInsn(Opcodes.ISTORE, 2); // n

        mn.visitVarInsn(Opcodes.ILOAD, 2);
        mn.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_CHAR);
        mn.visitVarInsn(Opcodes.ASTORE, 3); // out

        mn.visitVarInsn(Opcodes.ILOAD, 1);
        mn.visitVarInsn(Opcodes.ISTORE, 4); // k = seed

        mn.visitInsn(Opcodes.ICONST_0);
        mn.visitVarInsn(Opcodes.ISTORE, 5); // i = 0

        mn.visitLabel(lLoop);
        mn.visitVarInsn(Opcodes.ILOAD, 5);
        mn.visitVarInsn(Opcodes.ILOAD, 2);
        mn.visitJumpInsn(Opcodes.IF_ICMPGE, lEnd);

        mn.visitVarInsn(Opcodes.ILOAD, 5);
        mn.visitInsn(Opcodes.ICONST_3);
        mn.visitInsn(Opcodes.IMUL);
        mn.visitVarInsn(Opcodes.ISTORE, 6); // j = i * 3

        // b0 = enc.charAt(j) - 33
        mn.visitVarInsn(Opcodes.ALOAD, 0);
        mn.visitVarInsn(Opcodes.ILOAD, 6);
        mn.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mn.visitIntInsn(Opcodes.BIPUSH, 33);
        mn.visitInsn(Opcodes.ISUB);

        // b1 = (enc.charAt(j + 1) - 33) << 6
        mn.visitVarInsn(Opcodes.ALOAD, 0);
        mn.visitVarInsn(Opcodes.ILOAD, 6);
        mn.visitInsn(Opcodes.ICONST_1);
        mn.visitInsn(Opcodes.IADD);
        mn.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mn.visitIntInsn(Opcodes.BIPUSH, 33);
        mn.visitInsn(Opcodes.ISUB);
        mn.visitIntInsn(Opcodes.BIPUSH, 6);
        mn.visitInsn(Opcodes.ISHL);
        mn.visitInsn(Opcodes.IOR);

        // b2 = (enc.charAt(j + 2) - 33) << 12
        mn.visitVarInsn(Opcodes.ALOAD, 0);
        mn.visitVarInsn(Opcodes.ILOAD, 6);
        mn.visitInsn(Opcodes.ICONST_2);
        mn.visitInsn(Opcodes.IADD);
        mn.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mn.visitIntInsn(Opcodes.BIPUSH, 33);
        mn.visitInsn(Opcodes.ISUB);
        mn.visitIntInsn(Opcodes.BIPUSH, 12);
        mn.visitInsn(Opcodes.ISHL);
        mn.visitInsn(Opcodes.IOR);
        mn.visitVarInsn(Opcodes.ISTORE, 7); // v

        // out[i] = (char) (v ^ (k & 0xFFFF))
        mn.visitVarInsn(Opcodes.ALOAD, 3);
        mn.visitVarInsn(Opcodes.ILOAD, 5);
        mn.visitVarInsn(Opcodes.ILOAD, 7);
        mn.visitVarInsn(Opcodes.ILOAD, 4);
        mn.visitLdcInsn(0xFFFF);
        mn.visitInsn(Opcodes.IAND);
        mn.visitInsn(Opcodes.IXOR);
        mn.visitInsn(Opcodes.I2C);
        mn.visitInsn(Opcodes.CASTORE);

        // k = k * mul + add
        mn.visitVarInsn(Opcodes.ILOAD, 4);
        mn.visitLdcInsn(mul);
        mn.visitInsn(Opcodes.IMUL);
        mn.visitLdcInsn(add);
        mn.visitInsn(Opcodes.IADD);
        mn.visitVarInsn(Opcodes.ISTORE, 4);

        mn.visitIincInsn(5, 1);
        mn.visitJumpInsn(Opcodes.GOTO, lLoop);

        mn.visitLabel(lEnd);
        mn.visitTypeInsn(Opcodes.NEW, "java/lang/String");
        mn.visitInsn(Opcodes.DUP);
        mn.visitVarInsn(Opcodes.ALOAD, 3);
        mn.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/String", "<init>", "([C)V", false);
        mn.visitInsn(Opcodes.ARETURN);
        mn.visitMaxs(4, 8);
        mn.visitEnd();
        return mn;
    }

    private static byte[] buildHelperClass(String internalName) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL | Opcodes.ACC_SUPER,
            internalName, null, "java/lang/Object", null);

        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE,
            "a", "J", null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_VOLATILE,
            "b", "I", null, null).visitEnd();

        MethodVisitor clinit = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        clinit.visitLdcInsn(0x6A09E667F3BCC908L);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internalName, "a", "J");
        clinit.visitLdcInsn(0xBB67AE85);
        clinit.visitFieldInsn(Opcodes.PUTSTATIC, internalName, "b", "I");
        clinit.visitInsn(Opcodes.RETURN);
        clinit.visitMaxs(2, 0);
        clinit.visitEnd();

        // public static String dec(String enc, int seed, int mul, int add)
        // Locals: 0=enc, 1=seed, 2=mul, 3=add, 4=n, 5=out, 6=k, 7=i, 8=j, 9=v
        MethodVisitor mv = cw.visitMethod(
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
            "dec", "(Ljava/lang/String;III)Ljava/lang/String;", null, null
        );
        Label lLoop = new Label();
        Label lEnd = new Label();
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "length", "()I", false);
        mv.visitInsn(Opcodes.ICONST_3);
        mv.visitInsn(Opcodes.IDIV);
        mv.visitVarInsn(Opcodes.ISTORE, 4);

        mv.visitVarInsn(Opcodes.ILOAD, 4);
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_CHAR);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitVarInsn(Opcodes.ISTORE, 6);

        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitVarInsn(Opcodes.ISTORE, 7);

        mv.visitLabel(lLoop);
        mv.visitVarInsn(Opcodes.ILOAD, 7);
        mv.visitVarInsn(Opcodes.ILOAD, 4);
        mv.visitJumpInsn(Opcodes.IF_ICMPGE, lEnd);

        mv.visitVarInsn(Opcodes.ILOAD, 7);
        mv.visitInsn(Opcodes.ICONST_3);
        mv.visitInsn(Opcodes.IMUL);
        mv.visitVarInsn(Opcodes.ISTORE, 8);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ILOAD, 8);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mv.visitIntInsn(Opcodes.BIPUSH, 33);
        mv.visitInsn(Opcodes.ISUB);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ILOAD, 8);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IADD);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mv.visitIntInsn(Opcodes.BIPUSH, 33);
        mv.visitInsn(Opcodes.ISUB);
        mv.visitIntInsn(Opcodes.BIPUSH, 6);
        mv.visitInsn(Opcodes.ISHL);
        mv.visitInsn(Opcodes.IOR);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ILOAD, 8);
        mv.visitInsn(Opcodes.ICONST_2);
        mv.visitInsn(Opcodes.IADD);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C", false);
        mv.visitIntInsn(Opcodes.BIPUSH, 33);
        mv.visitInsn(Opcodes.ISUB);
        mv.visitIntInsn(Opcodes.BIPUSH, 12);
        mv.visitInsn(Opcodes.ISHL);
        mv.visitInsn(Opcodes.IOR);
        mv.visitVarInsn(Opcodes.ISTORE, 9);

        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitVarInsn(Opcodes.ILOAD, 7);
        mv.visitVarInsn(Opcodes.ILOAD, 9);
        mv.visitVarInsn(Opcodes.ILOAD, 6);
        mv.visitLdcInsn(0xFFFF);
        mv.visitInsn(Opcodes.IAND);
        mv.visitInsn(Opcodes.IXOR);
        mv.visitInsn(Opcodes.I2C);
        mv.visitInsn(Opcodes.CASTORE);

        mv.visitVarInsn(Opcodes.ILOAD, 6);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitInsn(Opcodes.IMUL);
        mv.visitVarInsn(Opcodes.ILOAD, 3);
        mv.visitInsn(Opcodes.IADD);
        mv.visitVarInsn(Opcodes.ISTORE, 6);

        mv.visitIincInsn(7, 1);
        mv.visitJumpInsn(Opcodes.GOTO, lLoop);

        mv.visitLabel(lEnd);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/String");
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/String", "<init>", "([C)V", false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(4, 10);
        mv.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class SafeClassWriter extends ClassWriter {
        private final ClassLoader cl;

        SafeClassWriter(int flags, ClassLoader cl) {
            super(flags);
            this.cl = cl;
        }

        @Override
        protected ClassLoader getClassLoader() {
            return cl;
        }

        @Override
        protected String getCommonSuperClass(String type1, String type2) {
            try {
                Class<?> c1 = Class.forName(type1.replace('/', '.'), false, cl);
                Class<?> c2 = Class.forName(type2.replace('/', '.'), false, cl);
                if (c1.isAssignableFrom(c2)) return type1;
                if (c2.isAssignableFrom(c1)) return type2;
                if (c1.isInterface() || c2.isInterface()) return "java/lang/Object";
                do {
                    c1 = c1.getSuperclass();
                } while (c1 != null && !c1.isAssignableFrom(c2));
                return c1 == null ? "java/lang/Object" : c1.getName().replace('.', '/');
            } catch (Throwable ignored) {
                return "java/lang/Object";
            }
        }
    }
}
