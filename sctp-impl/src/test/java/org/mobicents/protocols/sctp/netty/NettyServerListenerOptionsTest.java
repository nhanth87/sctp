package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Set;
import java.util.stream.Collectors;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.ChannelOption;
import io.netty.channel.sctp.SctpChannelOption;

import org.testng.annotations.Test;

/**
 * An accepted SCTP association takes its receive window from the LISTENING socket when the
 * peer's INIT arrives (rcvbuf / 2). SO_RCVBUF set afterwards on the accepted socket cannot widen
 * that window; it only raised the kernel's window-update threshold (rcvbuf >> rwnd_update_shift)
 * above the whole window. At 2,000 dialogs/s the server's 128 KiB window closed and was never
 * announced open again: the client sent one window per T3 timeout (bpftrace 2026-12-05,
 * sctp_eat_data -> SCTP_IERROR_IGNORE_TSN with rwnd 0 on the accepted association only).
 */
public class NettyServerListenerOptionsTest {

    private static ServerBootstrap bootstrap() throws Exception {
        NettySctpManagementImpl management = new NettySctpManagementImpl("listener-options-test");
        management.setOptionSoRcvbuf(8 * 1024 * 1024);
        management.setOptionSoSndbuf(4 * 1024 * 1024);
        ServerBootstrap b = new ServerBootstrap();
        NettyServerImpl.applySctpOptions(b, management);
        return b;
    }

    @Test(groups = { "functional" })
    public void acceptedAssociationsDoNotGetAReceiveBufferLargerThanTheirWindow() throws Exception {
        ServerBootstrap b = bootstrap();
        assertFalse("SO_RCVBUF on an accepted socket breaks window updates",
                b.config().childOptions().containsKey(SctpChannelOption.SO_RCVBUF));
        assertEquals(4 * 1024 * 1024, b.config().childOptions().get(SctpChannelOption.SO_SNDBUF));
    }

    /** Netty hands listener options to the JDK channel; an unsupported one fails bind(). */
    @Test(groups = { "functional" })
    public void everyListenerOptionIsOneTheJdkServerChannelSupports() throws Exception {
        Set<String> supported;
        try (com.sun.nio.sctp.SctpServerChannel probe = com.sun.nio.sctp.SctpServerChannel.open()) {
            supported = probe.supportedOptions().stream().map(o -> o.name()).collect(Collectors.toSet());
        }
        for (ChannelOption<?> option : bootstrap().config().options().keySet()) {
            // Netty names SCTP options "io.netty.channel.sctp.SctpChannelOption#SO_RCVBUF"
            String name = option.name().substring(option.name().lastIndexOf('#') + 1);
            assertTrue(name + " is not supported by the JDK SCTP server channel " + supported,
                    supported.contains(name));
        }
        assertTrue(bootstrap().config().options().containsKey(SctpChannelOption.SCTP_INIT_MAXSTREAMS));
    }

    @Test(groups = { "functional" })
    public void startupStatesTheWindowAcceptedAssociationsReallyGet() throws Exception {
        assertTrue(NettyServerImpl.acceptedWindowBelowConfigured(8388608, 262144));
        String warn = NettyServerImpl.acceptedWindowReport("srv", 8388608, 262144);
        assertTrue(warn, warn.contains("receive window of 131072") && warn.contains("net.core.rmem_default=8388608"));

        assertFalse(NettyServerImpl.acceptedWindowBelowConfigured(8388608, 8388608));
        assertFalse(NettyServerImpl.acceptedWindowBelowConfigured(null, 262144));
        assertFalse(NettyServerImpl.acceptedWindowBelowConfigured(8388608, null));
        assertTrue(NettyServerImpl.acceptedWindowReport("srv", 8388608, 8388608).contains("receive window of 4194304"));

        java.nio.file.Path f = java.nio.file.Files.createTempFile("rmem", ".txt");
        try {
            java.nio.file.Files.write(f, "262144\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            assertEquals(Integer.valueOf(262144), NettyServerImpl.readRmemDefault(f));
        } finally {
            java.nio.file.Files.delete(f);
        }
        assertEquals(null, NettyServerImpl.readRmemDefault(f));
    }
}
