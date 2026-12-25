package test.claudeonandroid;

import android.app.Activity;
import android.os.Bundle;
import java.io.*;
import java.net.*;

/** Runs files/test.sh in the app's own process group, with a CONNECT proxy that uses Android's name lookup. */
public class Main extends Activity {
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        new Thread(() -> {
            File dir = getFilesDir();
            try {
                ServerSocket server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
                new Thread(() -> { while (true) try { Socket s = server.accept(); new Thread(() -> serve(s)).start(); } catch (IOException e) { return; } }).start();
                ProcessBuilder p = new ProcessBuilder("/system/bin/sh", dir + "/test.sh").directory(dir).redirectErrorStream(true).redirectOutput(new File(dir, "out.txt"));
                p.environment().put("D", dir.getPath());
                p.environment().put("PROXY", "http://127.0.0.1:" + server.getLocalPort());
                try (FileWriter w = new FileWriter(new File(dir, "proxy.txt"))) { w.write("http://127.0.0.1:" + server.getLocalPort()); }
                int code = p.start().waitFor();
                try (FileWriter w = new FileWriter(new File(dir, "done.txt"))) { w.write("exit " + code + "\n"); }
            } catch (Exception e) {
                try (PrintWriter w = new PrintWriter(new File(dir, "done.txt"))) { e.printStackTrace(w); } catch (IOException ignored) {}
            }
        }).start();
    }

    static void serve(Socket c) {
        try {
            InputStream in = c.getInputStream();
            StringBuilder head = new StringBuilder();
            int ch;
            while (head.indexOf("\r\n\r\n") < 0 && (ch = in.read()) >= 0) head.append((char) ch);
            String[] first = head.toString().split("\r\n")[0].split(" ");
            if (!first[0].equals("CONNECT")) { c.getOutputStream().write("HTTP/1.1 405 No\r\n\r\n".getBytes()); c.close(); return; }
            int colon = first[1].lastIndexOf(':');
            Socket out = new Socket(first[1].substring(0, colon), Integer.parseInt(first[1].substring(colon + 1)));
            c.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".getBytes());
            new Thread(() -> pipe(c, out)).start();
            pipe(out, c);
        } catch (Exception e) { try { c.close(); } catch (IOException ignored) {} }
    }

    static void pipe(Socket a, Socket b) {
        byte[] buf = new byte[16384];
        try { int n; while ((n = a.getInputStream().read(buf)) > 0) b.getOutputStream().write(buf, 0, n); b.shutdownOutput(); } catch (IOException ignored) {}
    }
}
