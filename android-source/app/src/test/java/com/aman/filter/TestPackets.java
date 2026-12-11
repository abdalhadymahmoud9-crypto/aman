package com.aman.filter;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Builds the tunnel packets the tests feed to DnsFilter. */
final class TestPackets {
    private TestPackets() {}

    static final byte[] SRC4 = {10, 0, 0, 1};
    static final byte[] DST4 = {10, 0, 0, 2};
    static final byte[] SRC6 = v6("fd00:0:0:0:0:0:0:1");
    static final byte[] DST6 = v6("fd00:0:0:0:0:0:0:2");

    static byte[] v6(String addr) {
        byte[] out = new byte[16];
        String[] parts = addr.split(":");
        int fill = 0;
        for (String p : parts) {
            if (p.isEmpty()) { fill = 16 - 2 * (parts.length - 1); break; }
        }
        int pos = 0;
        boolean expanded = false;
        for (String p : parts) {
            if (p.isEmpty()) {
                if (expanded) continue;
                expanded = true;
                int groups = 0;
                for (String q : parts) if (!q.isEmpty()) groups++;
                fill = (8 - groups) * 2;
                pos += fill;
                continue;
            }
            int v = Integer.parseInt(p, 16);
            out[pos++] = (byte) (v >> 8);
            out[pos++] = (byte) v;
        }
        return out;
    }

    /** DNS message: header + one A/IN question. */
    static byte[] dnsQuestion(String name, int id) {
        ByteArrayOutputStream dns = new ByteArrayOutputStream();
        dns.write(id >> 8);
        dns.write(id & 0xFF);
        dns.write(0x01);        // RD
        dns.write(0x00);
        dns.write(0x00);        // QDCOUNT 1
        dns.write(0x01);
        for (int i = 0; i < 6; i++) dns.write(0);   // AN/NS/AR counts
        for (String label : name.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.US_ASCII);
            dns.write(b.length);
            dns.write(b, 0, b.length);
        }
        dns.write(0);           // end of name
        dns.write(0x00); dns.write(0x01);   // QTYPE A
        dns.write(0x00); dns.write(0x01);   // QCLASS IN
        return dns.toByteArray();
    }

    static byte[] udpV4(String name, int id, int srcPort) {
        byte[] dns = dnsQuestion(name, id);
        int udpLen = 8 + dns.length;
        int total = 20 + udpLen;
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0x45); p.write(0x00);
        p.write(total >> 8); p.write(total & 0xFF);
        p.write(0); p.write(0); p.write(0); p.write(0);
        p.write(64); p.write(17);
        p.write(0); p.write(0);
        p.write(SRC4, 0, 4);
        p.write(DST4, 0, 4);
        p.write(srcPort >> 8); p.write(srcPort & 0xFF);
        p.write(0); p.write(53);
        p.write(udpLen >> 8); p.write(udpLen & 0xFF);
        p.write(0); p.write(0);
        p.write(dns, 0, dns.length);
        return p.toByteArray();
    }

    static byte[] udpV6(String name, int id, int srcPort) {
        byte[] dns = dnsQuestion(name, id);
        int udpLen = 8 + dns.length;
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0x60); p.write(0); p.write(0); p.write(0);
        p.write(udpLen >> 8); p.write(udpLen & 0xFF);
        p.write(17);
        p.write(64);
        p.write(SRC6, 0, 16);
        p.write(DST6, 0, 16);
        p.write(srcPort >> 8); p.write(srcPort & 0xFF);
        p.write(0); p.write(53);
        p.write(udpLen >> 8); p.write(udpLen & 0xFF);
        p.write(0); p.write(0);
        p.write(dns, 0, dns.length);
        return p.toByteArray();
    }

    /** TCP SYN to port 53, IPv4. */
    static byte[] tcpSynV4(int srcPort, int seq) {
        int total = 20 + 20;
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0x45); p.write(0x00);
        p.write(total >> 8); p.write(total & 0xFF);
        p.write(0); p.write(0); p.write(0); p.write(0);
        p.write(64); p.write(6);
        p.write(0); p.write(0);
        p.write(SRC4, 0, 4);
        p.write(DST4, 0, 4);
        p.write(srcPort >> 8); p.write(srcPort & 0xFF);
        p.write(0); p.write(53);
        p.write(seq >>> 24); p.write(seq >>> 16); p.write(seq >>> 8); p.write(seq);
        p.write(0); p.write(0); p.write(0); p.write(0);   // ack
        p.write(0x50);                                     // data offset 5
        p.write(0x02);                                     // SYN
        p.write(0); p.write(0);                            // window
        p.write(0); p.write(0);                            // checksum
        p.write(0); p.write(0);                            // urgent
        return p.toByteArray();
    }

    /** TCP ACK to port 53, IPv6 (used to test the reset path on v6). */
    static byte[] tcpAckV6(int srcPort, int seq, int ack) {
        int seg = 20;
        ByteArrayOutputStream p = new ByteArrayOutputStream();
        p.write(0x60); p.write(0); p.write(0); p.write(0);
        p.write(seg >> 8); p.write(seg & 0xFF);
        p.write(6);
        p.write(64);
        p.write(SRC6, 0, 16);
        p.write(DST6, 0, 16);
        p.write(srcPort >> 8); p.write(srcPort & 0xFF);
        p.write(0); p.write(53);
        p.write(seq >>> 24); p.write(seq >>> 16); p.write(seq >>> 8); p.write(seq);
        p.write(ack >>> 24); p.write(ack >>> 16); p.write(ack >>> 8); p.write(ack);
        p.write(0x50);
        p.write(0x10);                                     // ACK
        p.write(0); p.write(0);
        p.write(0); p.write(0);
        p.write(0); p.write(0);
        return p.toByteArray();
    }

    /** A DNS reply payload echoing a question, with one A record. */
    static byte[] answer(String name, int id, byte[] addr) {
        byte[] q = dnsQuestion(name, id);
        byte[] dns = new byte[q.length + 16];
        System.arraycopy(q, 0, dns, 0, q.length);
        dns[2] = (byte) 0x81;      // QR + RD
        dns[3] = (byte) 0x80;      // RA
        dns[6] = 0;
        dns[7] = 1;                // ANCOUNT 1
        int o = q.length;
        dns[o] = (byte) 0xC0; dns[o + 1] = 0x0C;                      // pointer to the question name
        dns[o + 2] = 0x00; dns[o + 3] = 0x01;                          // type A
        dns[o + 4] = 0x00; dns[o + 5] = 0x01;                          // class IN
        dns[o + 6] = 0x00; dns[o + 7] = 0x00; dns[o + 8] = 0x0E; dns[o + 9] = 0x10;  // ttl 3600
        dns[o + 10] = 0x00; dns[o + 11] = 0x04;                        // rdlength
        System.arraycopy(addr, 0, dns, o + 12, 4);
        return dns;
    }
}
