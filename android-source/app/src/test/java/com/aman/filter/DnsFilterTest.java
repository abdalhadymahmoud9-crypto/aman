package com.aman.filter;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;

/** Packet-level tests for the tunnel: parse, NXDOMAIN, upstream wrap, TCP reset. */
public class DnsFilterTest {

    private static final int ID = 0x1A2B;
    private static final byte[] A_RECORD = {93, (byte) 184, (byte) 216, 34};
    private static final int CLIENT_PORT = 12345;

    // ---- parsing ----

    @Test public void parsesIpv4Query() {
        byte[] pkt = TestPackets.udpV4("sub.example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        assertNotNull(q);
        assertEquals("sub.example.com", q.qname);
        assertEquals(ID, q.id);
        assertEquals(4, q.version);
        assertEquals(20, q.ipHeaderLen);
        assertEquals(20 + 8, q.dnsOffset);
        assertEquals(pkt.length - 28, q.questionLen);
        assertEquals(CLIENT_PORT, q.srcPort);
        assertEquals(53, q.dstPort);
    }

    @Test public void parsesIpv6Query() {
        byte[] pkt = TestPackets.udpV6("sub.example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        assertNotNull("IPv6 DNS queries must be filtered too", q);
        assertEquals("sub.example.com", q.qname);
        assertEquals(6, q.version);
        assertEquals(40, q.ipHeaderLen);
        assertEquals(48, q.dnsOffset);
    }

    @Test public void lowercasesTheQuestion() {
        byte[] pkt = TestPackets.udpV4("SuB.Example.COM", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        assertEquals("sub.example.com", q.qname);
    }

    @Test public void rejectsNonDnsTraffic() {
        byte[] pkt = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        byte[] otherPort = pkt.clone();
        otherPort[23] = (byte) 443;                       // dst port 443
        assertNull(DnsFilter.parse(otherPort, otherPort.length));

        byte[] tcp = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        tcp[9] = 6;                                       // protocol TCP
        assertNull(DnsFilter.parse(tcp, tcp.length));

        byte[] v6Tcp = TestPackets.udpV6("example.com", ID, CLIENT_PORT);
        v6Tcp[6] = 6;
        assertNull(DnsFilter.parse(v6Tcp, v6Tcp.length));
    }

    @Test public void rejectsMalformed() {
        assertNull(DnsFilter.parse(null, 0));
        assertNull(DnsFilter.parse(new byte[]{1, 2, 3}, 3));
        byte[] truncated = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        assertNull(DnsFilter.parse(truncated, 30));

        byte[] twoQuestions = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        twoQuestions[33] = 2;                             // QDCOUNT 2
        assertNull(DnsFilter.parse(twoQuestions, twoQuestions.length));

        byte[] badLabel = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        badLabel[40] = (byte) 0xC0;                        // compression pointer in question
        assertNull(DnsFilter.parse(badLabel, badLabel.length));

        byte[] version5 = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        version5[0] = 0x55;
        assertNull(DnsFilter.parse(version5, version5.length));
    }

    @Test public void toleratesOptionsInTheIpv4Header() {
        byte[] base = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        byte[] withOptions = new byte[base.length + 4];
        withOptions[0] = 0x46;                             // ihl 6
        System.arraycopy(base, 1, withOptions, 1, 19);
        int total = base.length + 4;
        withOptions[2] = (byte) (total >> 8);
        withOptions[3] = (byte) total;
        System.arraycopy(base, 20, withOptions, 24, base.length - 20);
        DnsFilter.Query q = DnsFilter.parse(withOptions, withOptions.length);
        assertNotNull(q);
        assertEquals(32, q.dnsOffset);
        assertEquals("example.com", q.qname);
    }

    // ---- NXDOMAIN ----

    @Test public void nxdomainIpv4IsWellFormed() {
        byte[] pkt = TestPackets.udpV4("blocked.example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        byte[] nx = DnsFilter.nxdomain(pkt, pkt.length, q);

        assertEquals(20 + 8 + q.questionLen, nx.length);
        assertEquals(ID, u16(nx, 28));
        int flags = u16(nx, 30);
        assertTrue("QR set", (flags & 0x8000) != 0);
        assertEquals("RCODE NXDOMAIN", 3, flags & 0xF);
        assertTrue("RD echoed", (flags & 0x0100) != 0);
        assertTrue("RA set", (flags & 0x0080) != 0);
        assertEquals(1, u16(nx, 32));                      // QDCOUNT
        assertEquals(0, u16(nx, 34));                      // ANCOUNT
        assertArrayEquals(TestPackets.DST4, Arrays.copyOfRange(nx, 12, 16));   // from the resolver
        assertArrayEquals(TestPackets.SRC4, Arrays.copyOfRange(nx, 16, 20));
        assertEquals(53, u16(nx, 20));
        assertEquals(CLIENT_PORT, u16(nx, 22));
        assertEquals(0, ipChecksumValid(nx, 20) ? 0 : 1);
        assertArrayEquals(Arrays.copyOfRange(pkt, 40, pkt.length), Arrays.copyOfRange(nx, 40, nx.length));
    }

    @Test public void nxdomainIpv6IsWellFormed() {
        byte[] pkt = TestPackets.udpV6("blocked.example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        byte[] nx = DnsFilter.nxdomain(pkt, pkt.length, q);

        assertEquals(40 + 8 + q.questionLen, nx.length);
        assertEquals(6, (nx[0] >> 4) & 0xF);
        assertEquals(8 + q.questionLen, u16(nx, 4));       // payload length
        assertEquals(17, nx[6] & 0xFF);
        assertArrayEquals(TestPackets.DST6, Arrays.copyOfRange(nx, 8, 24));
        assertArrayEquals(TestPackets.SRC6, Arrays.copyOfRange(nx, 24, 40));
        assertEquals(53, u16(nx, 40));
        assertEquals(CLIENT_PORT, u16(nx, 42));
        assertEquals(3, u16(nx, 50) & 0xF);
        assertTrue("UDP checksum is mandatory over IPv6", u16(nx, 46) != 0);
        assertTrue("IPv6 UDP checksum verifies", udpChecksumV6Valid(nx, 8 + q.questionLen));
    }

    // ---- upstream replies ----

    @Test public void wrapResponseIpv4SwapsEndpoints() {
        byte[] pkt = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        byte[] reply = TestPackets.answer("example.com", ID, A_RECORD);
        byte[] out = DnsFilter.wrapResponse(pkt, q, reply);

        assertEquals(20 + 8 + reply.length, out.length);
        assertEquals(53, u16(out, 20));
        assertEquals(CLIENT_PORT, u16(out, 22));
        assertEquals(8 + reply.length, u16(out, 24));
        assertArrayEquals(TestPackets.DST4, Arrays.copyOfRange(out, 12, 16));
        assertTrue(ipChecksumValid(out, 20));
        assertArrayEquals(reply, Arrays.copyOfRange(out, 28, out.length));
    }

    @Test public void wrapResponseIpv6ChecksumsThePayload() {
        byte[] pkt = TestPackets.udpV6("example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        byte[] reply = TestPackets.answer("example.com", ID, A_RECORD);
        byte[] out = DnsFilter.wrapResponse(pkt, q, reply);

        assertEquals(40 + 8 + reply.length, out.length);
        assertEquals(53, u16(out, 40));
        assertEquals(CLIENT_PORT, u16(out, 42));
        assertTrue(udpChecksumV6Valid(out, 8 + reply.length));
        assertArrayEquals(reply, Arrays.copyOfRange(out, 48, out.length));
    }

    @Test public void matchesIdRejectsAStaleReply() {
        byte[] pkt = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        DnsFilter.Query q = DnsFilter.parse(pkt, pkt.length);
        assertTrue(DnsFilter.matchesId(TestPackets.answer("example.com", ID, new byte[]{1, 1, 1, 1}), q));
        assertFalse(DnsFilter.matchesId(TestPackets.answer("example.com", ID + 1, new byte[]{1, 1, 1, 1}), q));
        assertFalse(DnsFilter.matchesId(new byte[0], q));
        assertFalse(DnsFilter.matchesId(null, q));
    }

    // ---- TCP DNS ----

    @Test public void tcpDnsIsRecognised() {
        byte[] syn = TestPackets.tcpSynV4(CLIENT_PORT, 1000);
        assertTrue(DnsFilter.isTcpDns(syn, syn.length));
        assertFalse(DnsFilter.isTcpDns(TestPackets.udpV4("example.com", ID, CLIENT_PORT), 40));
        byte[] otherPort = TestPackets.tcpSynV4(CLIENT_PORT, 1000);
        otherPort[23] = (byte) 443;
        assertFalse(DnsFilter.isTcpDns(otherPort, otherPort.length));
    }

    @Test public void tcpSynGetsResetAckIpv4() {
        byte[] syn = TestPackets.tcpSynV4(CLIENT_PORT, 1000);
        byte[] rst = DnsFilter.tcpReset(syn, syn.length);
        assertNotNull(rst);
        assertEquals(20 + 20, rst.length);
        assertEquals(53, u16(rst, 20));
        assertEquals(CLIENT_PORT, u16(rst, 22));
        assertEquals(0, u32(rst, 24));                     // seq 0 for a reset of a SYN
        assertEquals(1001, u32(rst, 28));                  // ack = their seq + 1
        assertEquals(0x14, rst[33] & 0xFF);                // RST | ACK
        assertTrue(ipChecksumValid(rst, 20));
        assertTrue(tcpChecksumV4Valid(rst, 20));
    }

    @Test public void tcpAckGetsBareResetIpv6() {
        byte[] ack = TestPackets.tcpAckV6(CLIENT_PORT, 7, 9);
        byte[] rst = DnsFilter.tcpReset(ack, ack.length);
        assertNotNull(rst);
        assertEquals(40 + 20, rst.length);
        assertEquals(53, u16(rst, 40));
        assertEquals(CLIENT_PORT, u16(rst, 42));
        assertEquals(9, u32(rst, 44));                     // seq = their ack
        assertEquals(0, u32(rst, 48));
        assertEquals(0x04, rst[53] & 0xFF);                // RST only
        assertTrue(udpOrTcpChecksumV6Valid(rst, 6, 20));
    }

    @Test public void tcpResetRefusesNonTcp() {
        byte[] udp = TestPackets.udpV4("example.com", ID, CLIENT_PORT);
        assertNull(DnsFilter.tcpReset(udp, udp.length));
    }

    // ---- forwarding against a local server (no internet in the test) ----

    @Test public void forwardsAndReturnsTheReplyPayload() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(4000);
            byte[] reply = TestPackets.answer("example.com", ID, A_RECORD);
            Thread responder = new Thread(() -> {
                try {
                    byte[] buf = new byte[1024];
                    DatagramPacket in = new DatagramPacket(buf, buf.length);
                    server.receive(in);
                    server.send(new DatagramPacket(reply, reply.length, in.getSocketAddress()));
                } catch (Exception ignored) {
                }
            });
            responder.start();
            byte[] payload = TestPackets.dnsQuestion("example.com", ID);
            try (DatagramSocket client = new DatagramSocket()) {
                byte[] got = DnsFilter.forward(client, payload,
                        InetAddress.getLoopbackAddress(), server.getLocalPort(), 4000);
                assertArrayEquals(reply, got);
            }
            responder.join(4000);
        }
    }

    // ---- independent checksum verification (deliberately not reusing DnsFilter's code) ----

    private static int u16(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    private static long u32(byte[] b, int i) {
        return ((long) (b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    private static long sum(long acc, byte[] b, int from, int to) {
        for (int i = from; i < to; i += 2) {
            int hi = b[i] & 0xFF;
            int lo = (i + 1 < to) ? (b[i + 1] & 0xFF) : 0;
            acc += (hi << 8) | lo;
        }
        return acc;
    }

    private static boolean foldIsZero(long sum) {
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (sum & 0xFFFF) == 0xFFFF;
    }

    private static boolean ipChecksumValid(byte[] pkt, int ipHdr) {
        return foldIsZero(sum(0, pkt, 0, ipHdr));
    }

    private static boolean tcpChecksumV4Valid(byte[] pkt, int ipHdr) {
        long sum = sum(0, pkt, 12, 20);
        sum += 6;
        sum += 20;
        sum = sum(sum, pkt, ipHdr, ipHdr + 20);
        return foldIsZero(sum);
    }

    private static boolean udpChecksumV6Valid(byte[] pkt, int udpLen) {
        long sum = sum(0, pkt, 8, 40);
        sum += udpLen;
        sum += 17;
        sum = sum(sum, pkt, 40, 40 + udpLen);
        return foldIsZero(sum);
    }

    private static boolean udpOrTcpChecksumV6Valid(byte[] pkt, int proto, int segLen) {
        long sum = sum(0, pkt, 8, 40);
        sum += segLen;
        sum += proto;
        sum = sum(sum, pkt, 40, 40 + segLen);
        return foldIsZero(sum);
    }
}
