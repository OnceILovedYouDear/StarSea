package com.islandrelay.qqsend;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SenderValidationTest {

    @Test
    public void acceptsFriendUid() {
        assertTrue(Sender.isValidPeerUid(1, "u_abcdef123456"));
        assertTrue(Sender.isValidPeerUid(1, "u_A1b2_C3-d4"));
        assertTrue(Sender.isValidPeerUid(1, "u_ab+c/d="));
    }

    @Test
    public void acceptsGroupNumber() {
        assertTrue(Sender.isValidPeerUid(2, "12345"));
        assertTrue(Sender.isValidPeerUid(2, "123456789012345"));
    }

    @Test
    public void rejectsRawTitlesAndMalformedUid() {
        assertFalse(Sender.isValidPeerUid(1, null));
        assertFalse(Sender.isValidPeerUid(1, ""));
        assertFalse(Sender.isValidPeerUid(1, "张三"));
        assertFalse(Sender.isValidPeerUid(1, "StarSeaTestNoSuchConv"));
        assertFalse(Sender.isValidPeerUid(1, "1234567890"));
        assertFalse(Sender.isValidPeerUid(1, "u_ab"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc def"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\ndef"));
        assertFalse(Sender.isValidPeerUid(1, "u_abc\n"));
        assertFalse(Sender.isValidPeerUid(2, "abcde"));
        assertFalse(Sender.isValidPeerUid(2, "1234"));
        assertFalse(Sender.isValidPeerUid(2, "1234567890123456"));
        assertFalse(Sender.isValidPeerUid(2, "u_abcdef123456"));
    }

    @Test
    public void rejectsUnknownChatTypes() {
        assertFalse(Sender.isValidPeerUid(0, "u_abcdef123456"));
        assertFalse(Sender.isValidPeerUid(3, "123456"));
    }
}
