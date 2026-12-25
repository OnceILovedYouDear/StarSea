package com.islandrelay.qqsend;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * CommandServer 纯 JVM 协议与安全单测：
 * 覆盖有界行读取（防 OOM）、未认证/未配置 token 静默关闭、回环地址 fail-closed 校验与 SO_REUSEADDR。
 */
public class CommandServerProtocolTest {

    @Test
    public void readBoundedLine_handlesLfCrlfEmptyUtf8AndEof() throws Exception {
        byte[] data = "AUTH\ttoken123\r\nPING\n\n你好世界\r\nTAIL".getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream in = new ByteArrayInputStream(data);

        assertEquals("AUTH\ttoken123", CommandServer.readBoundedLine(in, 1024));
        assertEquals("PING", CommandServer.readBoundedLine(in, 1024));
        assertEquals("", CommandServer.readBoundedLine(in, 1024));
        assertEquals("你好世界", CommandServer.readBoundedLine(in, 1024));
        assertEquals("TAIL", CommandServer.readBoundedLine(in, 1024));
        assertNull(CommandServer.readBoundedLine(in, 1024));
    }

    @Test
    public void readBoundedLine_emptyStreamReturnsNull() throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[0]);
        assertNull(CommandServer.readBoundedLine(in, 64));
    }

    @Test
    public void readBoundedLine_acceptsExactLimitAndRejectsOverflow() throws Exception {
        // 恰好等于 maxBytes（不含 '\n'）允许通过
        byte[] exact = new byte[16 + 1];
        Arrays.fill(exact, 0, 16, (byte) 'a');
        exact[16] = '\n';
        assertEquals("aaaaaaaaaaaaaaaa",
                CommandServer.readBoundedLine(new ByteArrayInputStream(exact), 16));

        // 超过 maxBytes 1 字节立即抛出 LineTooLongException，且不再消费后续流
        byte[] over = new byte[32];
        Arrays.fill(over, (byte) 'b');
        ByteArrayInputStream overIn = new ByteArrayInputStream(over);
        try {
            CommandServer.readBoundedLine(overIn, 16);
            fail("expected LineTooLongException");
        } catch (CommandServer.LineTooLongException expected) {
            // 读取到第 17 字节时立即中止，剩余 15 字节未被吞入堆内存
            assertEquals(15, overIn.available());
        }
    }

    @Test
    public void readBoundedLine_enforcesDefault64KiBLimit() throws Exception {
        assertEquals(65536, CommandServer.MAX_LINE_BYTES);

        byte[] okBuf = new byte[CommandServer.MAX_LINE_BYTES + 1];
        Arrays.fill(okBuf, 0, CommandServer.MAX_LINE_BYTES, (byte) 'x');
        okBuf[CommandServer.MAX_LINE_BYTES] = '\n';
        String line = CommandServer.readBoundedLine(
                new ByteArrayInputStream(okBuf), CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.MAX_LINE_BYTES, line.length());

        byte[] tooBig = new byte[CommandServer.MAX_LINE_BYTES + 2];
        Arrays.fill(tooBig, 0, CommandServer.MAX_LINE_BYTES + 1, (byte) 'x');
        tooBig[CommandServer.MAX_LINE_BYTES + 1] = '\n';
        try {
            CommandServer.readBoundedLine(
                    new ByteArrayInputStream(tooBig), CommandServer.MAX_LINE_BYTES);
            fail("expected LineTooLongException for 65537-byte line");
        } catch (CommandServer.LineTooLongException expected) {
            // 预期超限异常
        }
    }

    @Test
    public void readBoundedLine_rejectsInvalidArgs() throws IOException {
        try {
            CommandServer.readBoundedLine(null, 16);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
        try {
            CommandServer.readBoundedLine(new ByteArrayInputStream(new byte[0]), 0);
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // ok
        }
    }

    @Test
    public void verifyAuthLine_matchesConstantTimeAndRejectsMalformed() {
        String tok = "secretToken_0123456789_abcdef";
        assertTrue(CommandServer.verifyAuthLine("AUTH\t" + tok, tok));
        assertTrue(CommandServer.verifyAuthLine("AUTH\t  " + tok + "  ", tok));

        assertFalse(CommandServer.verifyAuthLine("AUTH\twrong", tok));
        assertFalse(CommandServer.verifyAuthLine("AUTH\t", tok));
        assertFalse(CommandServer.verifyAuthLine("AUTH " + tok, tok));
        assertFalse(CommandServer.verifyAuthLine("auth\t" + tok, tok));
        assertFalse(CommandServer.verifyAuthLine("PING", tok));
        assertFalse(CommandServer.verifyAuthLine(null, tok));
        assertFalse(CommandServer.verifyAuthLine("AUTH\t" + tok, null));
        assertFalse(CommandServer.verifyAuthLine("AUTH\t" + tok, ""));
    }

    @Test
    public void authenticateSession_silentOnUnauthorizedAndNoToken() throws Exception {
        String tok = "valid_token_1234567890";

        // 1) 未配置 token：必须静默关闭，输出 0 字节，绝不返回 "ERR\tno-token-configured"
        ByteArrayOutputStream outNoTok = new ByteArrayOutputStream();
        CommandServer.AuthOutcome r1 = CommandServer.authenticateSession(
                new ByteArrayInputStream(("AUTH\t" + tok + "\n").getBytes(StandardCharsets.UTF_8)),
                outNoTok, null, CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.AuthOutcome.NO_TOKEN, r1);
        assertEquals(0, outNoTok.size());

        // 2) 未认证 / 错误 token：必须静默关闭，输出 0 字节，绝不返回 "ERR\tunauthorized"
        ByteArrayOutputStream outBad = new ByteArrayOutputStream();
        CommandServer.AuthOutcome r2 = CommandServer.authenticateSession(
                new ByteArrayInputStream("AUTH\twrong\n".getBytes(StandardCharsets.UTF_8)),
                outBad, tok, CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.AuthOutcome.UNAUTHORIZED, r2);
        assertEquals(0, outBad.size());

        // 3) 探测非 AUTH 命令（如 HTTP GET / PING）：同样静默输出 0 字节
        ByteArrayOutputStream outProbe = new ByteArrayOutputStream();
        CommandServer.AuthOutcome r3 = CommandServer.authenticateSession(
                new ByteArrayInputStream("PING\n".getBytes(StandardCharsets.UTF_8)),
                outProbe, tok, CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.AuthOutcome.UNAUTHORIZED, r3);
        assertEquals(0, outProbe.size());

        // 4) 空连接 EOF：静默输出 0 字节
        ByteArrayOutputStream outEof = new ByteArrayOutputStream();
        CommandServer.AuthOutcome r4 = CommandServer.authenticateSession(
                new ByteArrayInputStream(new byte[0]),
                outEof, tok, CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.AuthOutcome.EOF, r4);
        assertEquals(0, outEof.size());

        // 5) 认证通过：仅此时写出 "OK\tauthed\n"
        ByteArrayOutputStream outOk = new ByteArrayOutputStream();
        CommandServer.AuthOutcome r5 = CommandServer.authenticateSession(
                new ByteArrayInputStream(("AUTH\t" + tok + "\nPING\n").getBytes(StandardCharsets.UTF_8)),
                outOk, tok, CommandServer.MAX_LINE_BYTES);
        assertEquals(CommandServer.AuthOutcome.OK, r5);
        assertEquals("OK\tauthed\n", outOk.toString(StandardCharsets.UTF_8.name()));
    }

    @Test
    public void isAllowedPeer_rejectsNullAndNonLoopback() throws Exception {
        assertFalse(CommandServer.isAllowedPeer(null));
        assertTrue(CommandServer.isAllowedPeer(InetAddress.getByName("127.0.0.1")));
        assertTrue(CommandServer.isAllowedPeer(InetAddress.getByName("::1")));
        assertFalse(CommandServer.isAllowedPeer(InetAddress.getByName("192.168.1.10")));
        assertFalse(CommandServer.isAllowedPeer(InetAddress.getByName("0.0.0.0")));
    }

    @Test
    public void openLoopbackServer_enablesReuseAddressAndBindsLoopback() throws Exception {
        try (ServerSocket ss = CommandServer.openLoopbackServer(0, 4)) {
            assertTrue(ss.getReuseAddress());
            assertTrue(ss.getInetAddress().isLoopbackAddress());
            assertTrue(ss.getLocalPort() > 0);
        }
    }
}
