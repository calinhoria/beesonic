import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.objectweb.asm.*;

/**
 * Makes NewPipeExtractor usable on Android 8 and 9: its calls to URLDecoder.decode and URLEncoder.encode that take
 * a Charset (Java 10, Android 13) go to com.tvdlna.app.cast.Compat instead.
 *
 * usage: java -cp asm.jar PatchNewPipe.java in.jar out.jar
 */
public class PatchNewPipe {
    public static void main(String[] args) throws Exception {
        int patched = 0;
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(args[0]));
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(args[1]))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                byte[] data = in.readAllBytes();
                if (entry.getName().endsWith(".class") && entry.getName().startsWith("org/schabi/newpipe/extractor/")) {
                    byte[] changed = transform(data);
                    if (changed != null) { data = changed; patched++; }
                }
                out.putNextEntry(new ZipEntry(entry.getName()));
                out.write(data);
                out.closeEntry();
            }
        }
        System.out.println("patched classes: " + patched);
    }

    static byte[] transform(byte[] data) {
        boolean[] touched = {false};
        ClassReader reader = new ClassReader(data);
        ClassWriter writer = new ClassWriter(0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, name, desc, sig, ex)) {
                    @Override
                    public void visitMethodInsn(int op, String owner, String m, String d, boolean itf) {
                        if (op == Opcodes.INVOKESTATIC && d.startsWith("(Ljava/lang/String;Ljava/nio/charset/Charset;)")
                                && (owner.equals("java/net/URLDecoder") && m.equals("decode")
                                || owner.equals("java/net/URLEncoder") && m.equals("encode"))) {
                            touched[0] = true;
                            super.visitMethodInsn(op, "com/tvdlna/app/cast/Compat", m, d, false);
                        } else {
                            super.visitMethodInsn(op, owner, m, d, itf);
                        }
                    }
                };
            }
        }, 0);
        return touched[0] ? writer.toByteArray() : null;
    }
}
