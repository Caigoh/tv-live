package com.github.caigoh.mytvnativeswitch;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.Charset;

/**
 * 通过电视本机 adbd（127.0.0.1:5555）执行 root shell 命令。
 *
 * 这台酷开 4.2.2 电视的内置 /system/xbin/su 只允许 uid 0 / 2000，
 * 普通 App 调用直接返回 "uid not allowed to su"。而系统 ro.debuggable=1
 * 且 service.adb.root=1，本机 adbd 以 root 运行且不校验 adb key：
 * App 走标准 ADB 协议连本机回环口，就能拿到 uid=0 的 shell，无需改动系统文件。
 */
public final class LocalAdbShell {
    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;
    private static final int VERSION = 0x01000000;
    private static final int MAXDATA = 4096;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private LocalAdbShell() {
    }

    public static String exec(String command, int timeoutMs) throws Exception {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", 5555), Math.min(timeoutMs, 3000));
            socket.setSoTimeout(Math.min(timeoutMs, 8000));
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            send(out, A_CNXN, VERSION, MAXDATA, "host::\0".getBytes(UTF8));
            Message m = read(in);
            if (m.cmd == A_AUTH) {
                throw new Exception("本机 adbd 需要 ADB 授权，无法自动执行 root 命令");
            }
            if (m.cmd != A_CNXN) {
                throw new Exception("本机 adbd 握手失败: " + Integer.toHexString(m.cmd));
            }

            long deadline = System.currentTimeMillis() + timeoutMs;
            int localId = 1;
            // 冷启动后 adbd 是 uid 2000(shell)，本机 /system/xbin/su 允许 2000 提权到 root；
            // 每次包一层 su 0，避免依赖开机时 adbd 恰好处于 root 模式。
            String quoted = command.replace("'", "'\\''");
            byte[] svc = ("shell:su 0 sh -c '" + quoted + "'\0").getBytes(UTF8);
            send(out, A_OPEN, localId, 0, svc);

            int remoteId = -1;
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            while (System.currentTimeMillis() < deadline) {
                m = read(in);
                if (m.cmd == A_OKAY) {
                    if (remoteId < 0) {
                        remoteId = (int) m.arg0;
                    }
                } else if (m.cmd == A_WRTE) {
                    if (remoteId < 0) {
                        remoteId = (int) m.arg0;
                    }
                    if (m.data != null && m.data.length > 0) {
                        result.write(m.data);
                    }
                    send(out, A_OKAY, localId, remoteId, null);
                } else if (m.cmd == A_CLSE) {
                    break;
                }
            }
            try {
                send(out, A_CLSE, localId, remoteId < 0 ? 0 : remoteId, null);
            } catch (Exception ignored) {
            }
            return new String(result.toByteArray(), UTF8);
        } catch (SocketTimeoutException e) {
            throw new Exception("root shell 执行超时");
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static final class Message {
        int cmd;
        int arg0;
        int arg1;
        byte[] data;
    }

    private static void send(OutputStream out, int cmd, int arg0, int arg1, byte[] data) throws Exception {
        int len = data == null ? 0 : data.length;
        int sum = 0;
        if (data != null) {
            for (byte b : data) {
                sum += (b & 0xff);
            }
        }
        ByteBuffer buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(cmd);
        buf.putInt(arg0);
        buf.putInt(arg1);
        buf.putInt(len);
        buf.putInt(sum);
        buf.putInt(cmd ^ 0xffffffff);
        out.write(buf.array());
        if (data != null && len > 0) {
            out.write(data);
        }
        out.flush();
    }

    private static Message read(InputStream in) throws Exception {
        byte[] hdr = readFully(in, 24);
        ByteBuffer buf = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
        Message m = new Message();
        m.cmd = buf.getInt();
        m.arg0 = buf.getInt();
        m.arg1 = buf.getInt();
        int len = buf.getInt();
        buf.getInt(); // checksum
        int magic = buf.getInt();
        if ((m.cmd ^ 0xffffffff) != magic) {
            throw new Exception("ADB 数据包校验失败");
        }
        if (len < 0 || len > 1024 * 1024) {
            throw new Exception("ADB 数据包长度异常: " + len);
        }
        m.data = len > 0 ? readFully(in, len) : null;
        return m;
    }

    private static byte[] readFully(InputStream in, int n) throws Exception {
        byte[] b = new byte[n];
        int got = 0;
        while (got < n) {
            int r = in.read(b, got, n - got);
            if (r < 0) {
                throw new Exception("ADB 连接已断开");
            }
            got += r;
        }
        return b;
    }
}