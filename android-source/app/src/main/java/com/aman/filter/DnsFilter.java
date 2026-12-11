package com.aman.filter;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;

/**
 * IPv4 and IPv6 / UDP / DNS handling for the local tunnel, plus a TCP reset for
 * DNS over TCP.
 *
 * Only DNS traffic enters the tunnel, and only because the tunnel's DNS server
 * address is a fake one we own. Everything else on the phone keeps its normal
 * route, so a bug here can lose a DNS answer but can never blackhole the phone.
 *
 * Pure Java (no Android imports) so every packet builder below is unit tested on
 * the JVM: see android-source/app/src/test/java/com/aman/filter/DnsFilterTest.java.
 */
public final class DnsFilter {
    public static final int PROTO_TCP = 6;
    public static final int PROTO_UDP = 17;
    public static final int DNS_PORT = 53;
    public static final int IPV4_HEADER = 20;
    public static final int IPV6_HEADER = 40;
    public static final int UDP_HEADER = 8;
    public static final int TCP_HEADER = 20;
    public static final int DNS_HEADER = 12;
    public static final int RCODE_SERVFAIL = 2;
    public static final int RCODE_NXDOMAIN = 3;

    private static final int IPV4_MIN = IPV4_HEADER + UDP_HEADER + DNS_HEADER;
    private static final int IPV6_MIN = IPV6_HEADER + UDP_HEADER + DNS_HEADER;

    private DnsFilter() {}

    /** A parsed DNS question taken from a tunnel packet. */
    public static final class Query {
        /** Question name, lowercased, as it appeared on the wire. */
        public String qname;
        public int id;
        /** The query's flags word, so the response can echo the RD bit. */
        public int flags;
        /** 4 or 6. */
        public int version;
        /** 20 for IPv4 (including options), 40 for IPv6. */
        public int ipHeaderLen;
        /** Absolute offset of the DNS message inside the packet. */
        public int dnsOffset;
        /** Length of the DNS header plus the question, which is what a reply echoes. */
        public int questionLen;
        public int srcPort;
        public int dstPort;
    }

    /**
     * Parses a plain IPv4 or IPv6 UDP DNS query.
     * Returns null for anything else, including TCP, other ports, malformed
     * packets, and IPv6 packets carrying extension headers.
     */
    public static Query parse(byte[] pkt, int len) {
        if (pkt == null || len < IPV4_MIN) return null;
        int version = (pkt[0] >> 4) & 0xF;
        int ipHdr;
        if (version == 4) {
            ipHdr = (pkt[0] & 0xF) * 4;
            if (ipHdr < IPV4_HEADER || len < ipHdr + UDP_HEADER + DNS_HEADER) return null;
            if ((pkt[9] & 0xFF) != PROTO_UDP) return null;
        } else if (version == 6) {
            if (len < IPV6_MIN) return null;
            if ((pkt[6] & 0xFF) != PROTO_UDP) return null;
            ipHdr = IPV6_HEADER;
        } else {
            return null;
        }
        Query q = new Query();
        q.version = version;
        q.ipHeaderLen = ipHdr;
        q.srcPort = u16(pkt, ipHdr);
        q.dstPort = u16(pkt, ipHdr + 2);
        if (q.dstPort != DNS_PORT) return null;
        q.dnsOffset = ipHdr + UDP_HEADER;
        int dnsLen = len - q.dnsOffset;
        if (dnsLen < DNS_HEADER) return null;
        int o = q.dnsOffset;
        q.id = u16(pkt, o);
        q.flags = u16(pkt, o + 2);
        if (u16(pkt, o + 4) != 1) return null;              // exactly one question
        StringBuilder name = new StringBuilder();
        int p = o + DNS_HEADER;
        while (true) {
            if (p >= len) return null;
            int labelLen = pkt[p] & 0xFF;
            if (labelLen == 0) { p++; break; }
            if ((labelLen & 0xC0) != 0) return null;         // compression in a question: not valid
            if (p + 1 + labelLen > len) return null;
            if (name.length() > 0) name.append('.');
            for (int i = 0; i < labelLen; i++) name.append((char) (pkt[p + 1 + i] & 0xFF));
            p += 1 + labelLen;
            if (name.length() > 253) return null;
        }
        if (p + 4 > len) return null;                        // qtype + qclass
        q.qname = name.toString().toLowerCase(java.util.Locale.ROOT);
        q.questionLen = p + 4 - o;
        return q;
    }

    /** True when this packet is DNS over TCP (either IP version), which we answer with a reset. */
    public static boolean isTcpDns(byte[] pkt, int len) {
        if (pkt == null || len < IPV4_HEADER + TCP_HEADER) return false;
        int version = (pkt[0] >> 4) & 0xF;
        int ipHdr;
        if (version == 4) {
            ipHdr = (pkt[0] & 0xF) * 4;
            if (ipHdr < IPV4_HEADER || len < ipHdr + TCP_HEADER) return false;
            if ((pkt[9] & 0xFF) != PROTO_TCP) return false;
        } else if (version == 6) {
            if (len < IPV6_HEADER + TCP_HEADER) return false;
            if ((pkt[6] & 0xFF) != PROTO_TCP) return false;
            ipHdr = IPV6_HEADER;
        } else {
            return false;
        }
        return u16(pkt, ipHdr + 2) == DNS_PORT;
    }

    /** NXDOMAIN reply for a blocked name, echoing the question. */
    public static byte[] nxdomain(byte[] pkt, int len, Query q) {
        return error(pkt, len, q, RCODE_NXDOMAIN);
    }

    /**
     * An empty reply carrying an error code, echoing the question.
     * Used for blocked names (NXDOMAIN) and for upstream failures (SERVFAIL),
     * so a resolver that cannot answer says so instead of leaving the client
     * waiting for a timeout.
     */
    public static byte[] error(byte[] pkt, int len, Query q, int rcode) {
        byte[] dns = new byte[q.questionLen];
        dns[0] = (byte) (q.id >> 8);
        dns[1] = (byte) q.id;
        int flags = 0x8000 | (q.flags & 0x0100) | 0x0080 | (rcode & 0xF);   // QR, RD, RA, code
        dns[2] = (byte) (flags >> 8);
        dns[3] = (byte) flags;
        dns[5] = 1;                                                  // QDCOUNT 1, others 0
        System.arraycopy(pkt, q.dnsOffset + DNS_HEADER, dns, DNS_HEADER, q.questionLen - DNS_HEADER);
        return response(pkt, q, dns);
    }

    /** Wraps an upstream DNS answer back into a tunnel packet for this query. */
    public static byte[] wrapResponse(byte[] pkt, Query q, byte[] dnsPayload) {
        return response(pkt, q, dnsPayload);
    }

    private static byte[] response(byte[] pkt, Query q, byte[] dns) {
        return q.version == 6 ? responseV6(pkt, q, dns) : responseV4(pkt, q, dns);
    }

    private static byte[] responseV4(byte[] pkt, Query q, byte[] dns) {
        int ipHdr = q.ipHeaderLen;
        int udpLen = UDP_HEADER + dns.length;
        int total = ipHdr + udpLen;
        byte[] out = new byte[total];
        System.arraycopy(pkt, 0, out, 0, ipHdr);
        out[2] = (byte) (total >> 8);
        out[3] = (byte) total;
        System.arraycopy(pkt, 12, out, 16, 4);          // src <- old dst
        System.arraycopy(pkt, 16, out, 12, 4);          // dst <- old src
        out[8] = 64;                                    // TTL
        out[10] = 0;
        out[11] = 0;
        int csum = ipChecksum(out, ipHdr);
        out[10] = (byte) (csum >> 8);
        out[11] = (byte) csum;
        out[ipHdr] = pkt[ipHdr + 2];                    // src port <- old dst (53)
        out[ipHdr + 1] = pkt[ipHdr + 3];
        out[ipHdr + 2] = pkt[ipHdr];                    // dst port <- old src
        out[ipHdr + 3] = pkt[ipHdr + 1];
        out[ipHdr + 4] = (byte) (udpLen >> 8);
        out[ipHdr + 5] = (byte) udpLen;
        out[ipHdr + 6] = 0;                             // checksum 0 is legal for UDP over IPv4
        out[ipHdr + 7] = 0;
        System.arraycopy(dns, 0, out, ipHdr + UDP_HEADER, dns.length);
        return out;
    }

    private static byte[] responseV6(byte[] pkt, Query q, byte[] dns) {
        int udpLen = UDP_HEADER + dns.length;
        int total = IPV6_HEADER + udpLen;
        byte[] out = new byte[total];
        out[0] = 0x60;                                  // version 6, class 0, flow 0
        out[4] = (byte) (udpLen >> 8);
        out[5] = (byte) udpLen;
        out[6] = PROTO_UDP;
        out[7] = 64;                                    // hop limit
        System.arraycopy(pkt, 24, out, 8, 16);          // src <- old dst
        System.arraycopy(pkt, 8, out, 24, 16);          // dst <- old src
        out[40] = pkt[42];                              // src port <- old dst (53)
        out[41] = pkt[43];
        out[42] = pkt[40];                              // dst port <- old src
        out[43] = pkt[41];
        out[44] = (byte) (udpLen >> 8);
        out[45] = (byte) udpLen;
        System.arraycopy(dns, 0, out, IPV6_HEADER + UDP_HEADER, dns.length);
        int csum = checksumV6(out, PROTO_UDP, udpLen);  // mandatory over IPv6
        if (csum == 0) csum = 0xFFFF;
        out[46] = (byte) (csum >> 8);
        out[47] = (byte) csum;
        return out;
    }

    /**
     * Reset reply for a DNS query that arrived over TCP.
     *
     * We do not proxy TCP DNS. Without an answer the client would sit on the
     * connection until it timed out, which looks like a dead network; a reset
     * tells it immediately to try UDP instead.
     */
    public static byte[] tcpReset(byte[] pkt, int len) {
        if (!isTcpDns(pkt, len)) return null;
        int version = (pkt[0] >> 4) & 0xF;
        int ipHdr = version == 6 ? IPV6_HEADER : (pkt[0] & 0xF) * 4;
        boolean hasAck = (pkt[ipHdr + 13] & 0x10) != 0;
        long inSeq = u32(pkt, ipHdr + 4);
        long inAck = u32(pkt, ipHdr + 8);
        long seq = hasAck ? inAck : 0L;
        long ack = hasAck ? 0L : (inSeq + 1) & 0xFFFFFFFFL;
        int flags = hasAck ? 0x04 : 0x14;               // RST, or RST|ACK
        int segLen = TCP_HEADER;
        int total = (version == 6 ? IPV6_HEADER : ipHdr) + segLen;
        byte[] out = new byte[total];
        if (version == 6) {
            out[0] = 0x60;
            out[4] = (byte) (segLen >> 8);
            out[5] = (byte) segLen;
            out[6] = PROTO_TCP;
            out[7] = 64;
            System.arraycopy(pkt, 24, out, 8, 16);
            System.arraycopy(pkt, 8, out, 24, 16);
        } else {
            System.arraycopy(pkt, 0, out, 0, ipHdr);
            out[2] = (byte) (total >> 8);
            out[3] = (byte) total;
            System.arraycopy(pkt, 12, out, 16, 4);
            System.arraycopy(pkt, 16, out, 12, 4);
            out[8] = 64;
            out[10] = 0;
            out[11] = 0;
        }
        int t = version == 6 ? IPV6_HEADER : ipHdr;
        out[t] = pkt[ipHdr + 2];                        // src port <- old dst (53)
        out[t + 1] = pkt[ipHdr + 3];
        out[t + 2] = pkt[ipHdr];                        // dst port <- old src
        out[t + 3] = pkt[ipHdr + 1];
        putU32(out, t + 4, seq);
        putU32(out, t + 8, ack);
        out[t + 12] = 0x50;                             // data offset 5 words, no options
        out[t + 13] = (byte) flags;
        out[t + 14] = 0;                                // window 0
        out[t + 15] = 0;
        int csum = version == 6
                ? checksumV6(out, PROTO_TCP, segLen)
                : checksumV4(out, ipHdr, PROTO_TCP, segLen);
        if (csum == 0) csum = 0xFFFF;
        out[t + 16] = (byte) (csum >> 8);
        out[t + 17] = (byte) csum;
        if (version == 4) {
            int ipc = ipChecksum(out, ipHdr);
            out[10] = (byte) (ipc >> 8);
            out[11] = (byte) ipc;
        }
        return out;
    }

    /**
     * Sends one DNS payload to an upstream resolver through a protected socket
     * and returns the reply payload.
     */
    public static byte[] forward(DatagramSocket socket, byte[] dnsPayload, InetAddress upstream,
                                 int port, int timeoutMs) throws Exception {
        socket.setSoTimeout(timeoutMs);
        socket.send(new DatagramPacket(dnsPayload, dnsPayload.length, upstream, port));
        byte[] buf = new byte[4096];
        DatagramPacket resp = new DatagramPacket(buf, buf.length);
        socket.receive(resp);
        byte[] out = new byte[resp.getLength()];
        System.arraycopy(buf, 0, out, 0, out.length);
        return out;
    }

    /** True when a reply carries the same DNS transaction id as the query. */
    public static boolean matchesId(byte[] reply, Query q) {
        if (reply == null || reply.length < 2) return false;
        return u16(reply, 0) == q.id;
    }

    // ---- checksums and byte helpers ----

    private static int u16(byte[] b, int i) {
        return ((b[i] & 0xFF) << 8) | (b[i + 1] & 0xFF);
    }

    private static long u32(byte[] b, int i) {
        return ((long) (b[i] & 0xFF) << 24) | ((b[i + 1] & 0xFF) << 16)
                | ((b[i + 2] & 0xFF) << 8) | (b[i + 3] & 0xFF);
    }

    private static void putU32(byte[] b, int i, long v) {
        b[i] = (byte) (v >>> 24);
        b[i + 1] = (byte) (v >>> 16);
        b[i + 2] = (byte) (v >>> 8);
        b[i + 3] = (byte) v;
    }

    private static long sumWords(byte[] b, int from, int to) {
        long sum = 0;
        int i = from;
        while (i + 1 < to) {
            sum += u16(b, i);
            i += 2;
        }
        if (i < to) sum += (b[i] & 0xFF) << 8;          // odd tail: pad with a zero byte
        return sum;
    }

    private static int fold(long sum) {
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        return (int) (~sum & 0xFFFF);
    }

    /** Header checksum over the first ipHdrLen bytes of an IPv4 header. */
    private static int ipChecksum(byte[] pkt, int ipHdrLen) {
        return fold(sumWords(pkt, 0, ipHdrLen));
    }

    private static int checksumV4(byte[] pkt, int ipHdr, int proto, int segLen) {
        long sum = sumWords(pkt, 12, 20);               // src + dst
        sum += proto;
        sum += segLen;
        sum += sumWords(pkt, ipHdr, ipHdr + segLen);
        return fold(sum);
    }

    private static int checksumV6(byte[] pkt, int proto, int segLen) {
        long sum = sumWords(pkt, 8, 40);                // src + dst
        sum += (segLen >>> 16) & 0xFFFF;
        sum += segLen & 0xFFFF;
        sum += proto;
        sum += sumWords(pkt, IPV6_HEADER, IPV6_HEADER + segLen);
        return fold(sum);
    }
}
