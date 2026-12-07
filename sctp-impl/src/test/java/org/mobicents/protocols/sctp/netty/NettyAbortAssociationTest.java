package org.mobicents.protocols.sctp.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.api.AssociationListener;
import org.mobicents.protocols.api.IpChannelType;
import org.mobicents.protocols.api.PayloadData;
import org.mobicents.protocols.sctp.SctpTransferTest;
import org.testng.annotations.Test;

/**
 * abortAssociation closes without the SCTP shutdown handshake. A graceful close of an association
 * whose peer no longer answers stays in the kernel until its retransmissions give up (minutes),
 * holding the local port: the client then cannot connect again ("Address already in use"), and
 * once the path is back both ends still wait for each other's backed-off retransmission (lab,
 * 2026-12-07: 88 s from the path being restored to the association being up again).
 */
public class NettyAbortAssociationTest {

    private static final String HOST = "127.0.0.1";
    private static final int SERVER_PORT = 2365;
    private static final int CLIENT_PORT = 2366;

    private static final class Recorder implements AssociationListener {
        final AtomicInteger up = new AtomicInteger();
        final AtomicInteger shutdown = new AtomicInteger();
        final AtomicInteger lost = new AtomicInteger();
        volatile CountDownLatch nextUp = new CountDownLatch(1);
        volatile CountDownLatch nextDown = new CountDownLatch(1);

        @Override
        public void onCommunicationUp(Association association, int maxInboundStreams, int maxOutboundStreams) {
            up.incrementAndGet();
            nextUp.countDown();
        }

        @Override
        public void onCommunicationShutdown(Association association) {
            shutdown.incrementAndGet();
            nextDown.countDown();
        }

        @Override
        public void onCommunicationLost(Association association) {
            lost.incrementAndGet();
            nextDown.countDown();
        }

        @Override
        public void onCommunicationRestart(Association association) {
        }

        @Override
        public void onPayload(Association association, PayloadData payloadData) {
        }

        @Override
        public void inValidStreamId(PayloadData payloadData) {
        }
    }

    @Test(groups = { "functional", "sctp" })
    public void abortedAssociationReportsLostAtThePeerAndReconnectsFromTheSamePort() throws Exception {
        if (!SctpTransferTest.checkSctpEnabled()) {
            return;
        }
        NettySctpManagementImpl management = new NettySctpManagementImpl("AbortAssociationTest");
        management.start();
        management.setConnectDelay(200);
        management.removeAllResources();
        Recorder server = new Recorder();
        Recorder client = new Recorder();
        try {
            management.addServer("srv", HOST, SERVER_PORT, IpChannelType.SCTP, false, 0, null);
            NettyAssociationImpl serverAssociation = (NettyAssociationImpl) management.addServerAssociation(HOST,
                    CLIENT_PORT, "srv", "srv-assoc", IpChannelType.SCTP);
            NettyAssociationImpl clientAssociation = (NettyAssociationImpl) management.addAssociation(HOST, CLIENT_PORT,
                    HOST, SERVER_PORT, "cli-assoc", IpChannelType.SCTP, null);
            serverAssociation.setAssociationListener(server);
            clientAssociation.setAssociationListener(client);
            management.startServer("srv");
            management.startAssociation("srv-assoc");
            management.startAssociation("cli-assoc");
            assertTrue("client up", client.nextUp.await(20, TimeUnit.SECONDS));
            assertTrue("server up", server.nextUp.await(20, TimeUnit.SECONDS));

            server.nextDown = new CountDownLatch(1);
            client.nextUp = new CountDownLatch(1);
            server.nextUp = new CountDownLatch(1);
            management.abortAssociation("cli-assoc");

            assertTrue("the peer learns of the abort", server.nextDown.await(10, TimeUnit.SECONDS));
            // The channel close that follows is reported as a shutdown too, after either kind of
            // stop; COMM_LOST is what tells an ABORT from the shutdown handshake.
            assertEquals("an ABORT is a lost association at the peer", 1, server.lost.get());

            // The association left the kernel with the close: the same local port is free at once.
            management.startAssociation("cli-assoc");
            assertTrue("client up again from the same port", client.nextUp.await(20, TimeUnit.SECONDS));
            assertTrue("server up again", server.nextUp.await(20, TimeUnit.SECONDS));
            assertEquals(2, client.up.get());
        } finally {
            try {
                management.stopAssociation("cli-assoc");
            } catch (Exception ignored) {
                // already stopped
            }
            Thread.sleep(300);
            management.stopAssociation("srv-assoc");
            management.stopServer("srv");
            management.removeAssociation("cli-assoc");
            management.removeAssociation("srv-assoc");
            management.removeServer("srv");
            management.stop();
        }
    }

    @Test(groups = { "functional", "sctp" })
    public void stoppedAssociationStillShutsDownGracefully() throws Exception {
        if (!SctpTransferTest.checkSctpEnabled()) {
            return;
        }
        NettySctpManagementImpl management = new NettySctpManagementImpl("AbortAssociationGracefulTest");
        management.start();
        management.setConnectDelay(200);
        management.removeAllResources();
        Recorder server = new Recorder();
        Recorder client = new Recorder();
        try {
            management.addServer("srv", HOST, SERVER_PORT + 10, IpChannelType.SCTP, false, 0, null);
            NettyAssociationImpl serverAssociation = (NettyAssociationImpl) management.addServerAssociation(HOST,
                    CLIENT_PORT + 10, "srv", "srv-assoc", IpChannelType.SCTP);
            NettyAssociationImpl clientAssociation = (NettyAssociationImpl) management.addAssociation(HOST,
                    CLIENT_PORT + 10, HOST, SERVER_PORT + 10, "cli-assoc", IpChannelType.SCTP, null);
            serverAssociation.setAssociationListener(server);
            clientAssociation.setAssociationListener(client);
            management.startServer("srv");
            management.startAssociation("srv-assoc");
            management.startAssociation("cli-assoc");
            assertTrue("client up", client.nextUp.await(20, TimeUnit.SECONDS));
            assertTrue("server up", server.nextUp.await(20, TimeUnit.SECONDS));

            server.nextDown = new CountDownLatch(1);
            management.stopAssociation("cli-assoc");

            assertTrue("the peer sees the shutdown", server.nextDown.await(10, TimeUnit.SECONDS));
            assertEquals("a stop is a shutdown at the peer", 1, server.shutdown.get());
            assertEquals("and not a lost association", 0, server.lost.get());
        } finally {
            Thread.sleep(300);
            management.stopAssociation("srv-assoc");
            management.stopServer("srv");
            management.removeAssociation("cli-assoc");
            management.removeAssociation("srv-assoc");
            management.removeServer("srv");
            management.stop();
        }
    }
}
