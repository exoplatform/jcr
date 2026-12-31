/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */
package org.exoplatform.services.rpc.jgv3;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.jcr.RepositoryException;

import org.apache.lucene.analysis.KeywordAnalyzer;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.util.Version;
import org.jgroups.Address;
import org.jgroups.BytesMessage;
import org.jgroups.Message;
import org.jgroups.util.RspList;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Answers;

import org.exoplatform.commons.utils.PropertyManager;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.configuration.ConfigurationManagerImpl;
import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.jcr.impl.core.query.IndexCopyFromCoordinator;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.ispn.ClusterJavaSerializationMarshaller;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RemoteCommand;
import org.exoplatform.services.rpc.impl.AbstractRPCService.MessageBody;

/**
 * The nodes of a cluster in one JVM, each on the shipped JCR TCP stack bound to its own port: the commands, their results and
 * their failures cross the wire as they do between the nodes of a cluster.
 */
public class RPCServiceImplTest
{
   private static final String STACK = "jar:/conf/jcr/jgroups/jgroups-jcr-tcp.xml";

   private static final String PROPERTY_PREFIX = "exo.jcr.cluster.jgroups.";

   private static final String NODE_NAME = "exo.cluster.node.name";

   private final Map<String, String> formerProperties = new HashMap<>();

   private final List<Node> nodes = new ArrayList<>();

   private int[] ports;

   private Node node1;

   private Node node2;

   @Before
   public void setUp() throws Exception
   {
      ports = freePorts(2);
      node1 = new Node("node1", ports[0], ports);
      node2 = new Node("node2", ports[1], ports);
   }

   @After
   public void tearDown()
   {
      for (int i = nodes.size() - 1; i >= 0; i--)
      {
         nodes.get(i).stop();
      }
      formerProperties.forEach((name, value) -> {
         if (value == null)
         {
            System.clearProperty(name);
         }
         else
         {
            System.setProperty(name, value);
         }
      });
      PropertyManager.refresh();
   }

   @Test
   public void testResultsOfEveryNodeReachTheCaller() throws Exception
   {
      RemoteCommand bytes = node1.register("bytes", (node, args) -> (node + ":" + args[0]).getBytes(StandardCharsets.UTF_8));
      node2.register("bytes", (node, args) -> (node + ":" + args[0]).getBytes(StandardCharsets.UTF_8));
      RemoteCommand list = node1.register("list", (node, args) -> new ArrayList<>(List.of(node, args[0])));
      node2.register("list", (node, args) -> new ArrayList<>(List.of(node, args[0])));
      startNodes();

      Set<String> replies = new HashSet<>();
      for (Object reply : node1.executeCommandOnAllNodes(bytes, true, "arg"))
      {
         replies.add(new String((byte[])reply, StandardCharsets.UTF_8));
      }
      assertEquals(Set.of("node1:arg", "node2:arg"), replies);
      assertEquals(Set.of(List.of("node1", "arg"), List.of("node2", "arg")),
                   new HashSet<>(node1.executeCommandOnAllNodes(list, true, "arg")));
   }

   @Test
   public void testCommandSentWithoutWaitingRunsOnEveryNode() throws Exception
   {
      Set<String> ran = ConcurrentHashMap.newKeySet();
      CountDownLatch done = new CountDownLatch(2);
      RemoteCommand release = node1.register("release", (node, args) -> {
         ran.add(node + ":" + args[0]);
         done.countDown();
         return null;
      });
      node2.register("release", (node, args) -> {
         ran.add(node + ":" + args[0]);
         done.countDown();
         return null;
      });
      startNodes();

      assertEquals(List.of(), node1.executeCommandOnAllNodes(release, false, "arg"));

      assertTrue(done.await(10, TimeUnit.SECONDS));
      assertEquals(Set.of("node1:arg", "node2:arg"), ran);
   }

   @Test
   public void testFailureWithACauseOffTheAllowListReachesTheCallerDescribed() throws Exception
   {
      RemoteCommand failing = node1.register("failing", (node, args) -> {
         throw new RepositoryException("The item of " + node + " is gone");
      });
      node2.register("failing", (node, args) -> {
         throw new RepositoryException("The item of " + node + " is gone");
      });
      startNodes();

      List<Object> replies = node1.executeCommandOnAllNodes(failing, true);

      assertEquals(2, replies.size());
      Set<String> causes = new HashSet<>();
      for (Object reply : replies)
      {
         // The cause, a javax.jcr class, cannot be read by the caller: it travels as a failure that describes it
         RPCException failure = (RPCException)reply;
         assertEquals("Cannot execute the command failing", failure.getMessage());
         Throwable cause = failure.getCause();
         assertTrue(String.valueOf(cause), cause instanceof RPCException);
         causes.add(cause.getMessage());
         assertEquals(RPCServiceImplTest.class.getName(), cause.getStackTrace()[0].getClassName().replaceAll("\\$.*", ""));
      }
      assertEquals(Set.of("javax.jcr.RepositoryException: The item of node1 is gone",
                          "javax.jcr.RepositoryException: The item of node2 is gone"),
                   causes);
   }

   @Test
   public void testCommandUnknownToANodeIsAnsweredByAFailure() throws Exception
   {
      RemoteCommand localOnly = node1.register("localOnly", (node, args) -> "done by " + node);
      startNodes();

      List<Object> replies = node1.executeCommandOnAllNodes(localOnly, true);

      assertEquals(2, replies.size());
      assertTrue(replies.toString(), replies.contains("done by node1"));
      Object failure = replies.get(replies.indexOf("done by node1") == 0 ? 1 : 0);
      assertEquals("Command localOnly unkown, please register your command first", ((RPCException)failure).getMessage());
   }

   @Test
   public void testCommandReadFromThePartOfABufferItIsIn() throws Exception
   {
      node2.register("bytes", (node, args) -> (node + ":" + args[0]).getBytes(StandardCharsets.UTF_8));
      startNodes();
      ClusterJavaSerializationMarshaller marshaller = new ClusterJavaSerializationMarshaller();
      byte[] body = marshaller.objectToByteBuffer(new MessageBody(null, "bytes", new Serializable[]{"arg"}));
      // The message of a batch shares the buffer of the others
      byte[] buffer = new byte[body.length + 10];
      System.arraycopy(body, 0, buffer, 7, body.length);

      Object reply = node2.handle(new BytesMessage(null, buffer, 7, body.length));

      assertArrayEquals("node2:arg".getBytes(StandardCharsets.UTF_8),
                        (byte[])marshaller.objectFromByteBuffer((byte[])reply));
   }

   @Test(timeout = 60000)
   public void testCommandTheCoordinatorRegistersAfterTheCallIsAnswered() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "30000"));
      RemoteCommand late = node2.register("late", (node, args) -> node + ":" + args[0]);
      startNodes();
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try
      {
         Future<Object> reply = caller.submit(() -> node2.executeCommandOnCoordinator(late, true, "arg"));
         awaitRequests(node1, 1);
         node1.register("late", (node, args) -> node + ":" + args[0]);

         assertEquals("node1:arg", reply.get(20, TimeUnit.SECONDS));
      }
      finally
      {
         caller.shutdownNow();
      }
   }

   @Test(timeout = 60000)
   public void testCommandTheCoordinatorNeverRegistersIsRefusedAfterTheRetryTimeout() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "3000"));
      RemoteCommand missing = node2.register("missing", (node, args) -> "done by " + node);
      startNodes();

      long start = System.nanoTime();
      try
      {
         node2.executeCommandOnCoordinator(missing, true);
         fail("The coordinator has not registered the command");
      }
      catch (RPCException e)
      {
         assertEquals("Command missing unkown, please register your command first", e.getMessage());
      }
      long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

      assertTrue("Refused after " + elapsed + " ms", elapsed >= 3000);
      // Asked again about every second
      int requests = node1.requests.get();
      assertTrue("Asked " + requests + " times", requests >= 3 && requests <= 6);
   }

   @Test(timeout = 60000)
   public void testUnknownCommandIsRefusedAtOnceWithoutFailover() throws Exception
   {
      askingNodeWith(valueParam("allow-failover", "false"), valueParam("retry-timeout", "30000"));
      RemoteCommand missing = node2.register("missing", (node, args) -> "done by " + node);
      startNodes();

      try
      {
         node2.executeCommandOnCoordinator(missing, true);
         fail("The coordinator has not registered the command");
      }
      catch (RPCException e)
      {
         assertEquals("Command missing unkown, please register your command first", e.getMessage());
         assertEquals(1, node1.requests.get());
      }
   }

   @Test(timeout = 60000)
   public void testTheFailureTheCommandThrowsIsNotAskedAgain() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "3000"));
      AtomicInteger executions = new AtomicInteger();
      Body failing = (node, args) -> {
         executions.incrementAndGet();
         throw new RPCException("Refused by " + node);
      };
      RemoteCommand command = node2.register("failing", failing);
      node1.register("failing", failing);
      startNodes();

      try
      {
         node2.executeCommandOnCoordinator(command, true);
         fail("The command throws");
      }
      catch (RPCException e)
      {
         assertEquals("Cannot execute the command failing", e.getMessage());
         assertEquals("Refused by node1", e.getCause().getMessage());
      }
      assertEquals(1, executions.get());
   }

   @Test(timeout = 60000)
   public void testAnInterruptedWaitEndsWithTheRefusalAndKeepsTheInterrupt() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "30000"));
      RemoteCommand missing = node2.register("missing", (node, args) -> "done by " + node);
      startNodes();
      AtomicReference<RPCException> failure = new AtomicReference<>();
      AtomicBoolean interrupted = new AtomicBoolean();
      Thread caller = new Thread(() -> {
         try
         {
            node2.executeCommandOnCoordinator(missing, true);
         }
         catch (RPCException e)
         {
            failure.set(e);
         }
         interrupted.set(Thread.currentThread().isInterrupted());
      });

      caller.start();
      // An interrupt that comes before the wait ends it as soon as it starts
      awaitReplies(node2, 1);
      caller.interrupt();
      caller.join(10000);

      assertFalse("Still asking", caller.isAlive());
      assertEquals("Command missing unkown, please register your command first", failure.get().getMessage());
      assertTrue(interrupted.get());
   }

   @Test(timeout = 60000)
   public void testTheNewCoordinatorIsAskedWhenTheCoordinatorLeavesDuringTheWait() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "30000"));
      // Longer than the test waits: only the departure of the coordinator ends the pause in time
      node2.retryPause = 30000;
      RemoteCommand late = node2.register("late", (node, args) -> "done by " + node);
      startNodes();
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try
      {
         Future<Object> reply = caller.submit(() -> node2.executeCommandOnCoordinator(late, true));
         awaitReplies(node2, 1);
         node1.stop();

         // The asking node is now the coordinator
         assertEquals("done by node2", reply.get(15, TimeUnit.SECONDS));
      }
      finally
      {
         caller.shutdownNow();
      }
   }

   @Test(timeout = 60000)
   public void testTheNewCoordinatorIsAskedAgainUntilItRegistersTheCommand() throws Exception
   {
      int[] threePorts = freePorts(3);
      node1 = new Node("node1", threePorts[0], threePorts);
      node2 = new Node("node2", threePorts[1], threePorts);
      Node node3 = new Node("node3", threePorts[2], threePorts, valueParam("retry-timeout", "30000"));
      RemoteCommand late = node3.register("late", (node, args) -> "done by " + node);
      startNodes(node1, node2, node3);
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try
      {
         Future<Object> reply = caller.submit(() -> node3.executeCommandOnCoordinator(late, true));
         awaitReplies(node3, 1);
         node1.stop();
         // The second node is now the coordinator, and refuses the command too
         awaitRequests(node2, 1);
         node2.register("late", (node, args) -> "done by " + node);

         assertEquals("done by node2", reply.get(20, TimeUnit.SECONDS));
      }
      finally
      {
         caller.shutdownNow();
      }
   }

   @Test(timeout = 60000)
   public void testTheNewCoordinatorIsAskedWhenTheFormerOneStays() throws Exception
   {
      int[] threePorts = freePorts(3);
      node1 = new Node("node1", threePorts[0], threePorts);
      node2 = new Node("node2", threePorts[1], threePorts);
      Node node3 = new Node("node3", threePorts[2], threePorts);
      RemoteCommand late = node3.register("late", (node, args) -> "done by " + node);
      node2.register("late", (node, args) -> "done by " + node);
      startNodes(node1, node2, node3);
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try
      {
         Future<Object> reply = caller.submit(() -> node3.executeCommandOnCoordinator(late, true));
         awaitReplies(node3, 1);
         // As once two parts of a cluster are merged: another node is the coordinator, and the former one is still there
         node3.follow(node2);

         assertEquals("done by node2", reply.get(15, TimeUnit.SECONDS));
      }
      finally
      {
         caller.shutdownNow();
      }
   }

   @Test(timeout = 60000)
   public void testAResultThatRefusesAnotherCommandIsNotAskedAgain() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "3000"));
      AtomicInteger executions = new AtomicInteger();
      Body refusing = (node, args) -> {
         executions.incrementAndGet();
         return new RPCException("Command other unkown, please register your command first");
      };
      RemoteCommand command = node2.register("command", refusing);
      node1.register("command", refusing);
      startNodes();

      try
      {
         node2.executeCommandOnCoordinator(command, true);
         fail("The command gives a failure");
      }
      catch (RPCException e)
      {
         assertEquals("Command other unkown, please register your command first", e.getMessage());
      }
      assertEquals(1, executions.get());
   }

   @Test(timeout = 60000)
   public void testTheNewCoordinatorGetsTheSameCallWhenTheCoordinatorLeavesDuringTheCommand() throws Exception
   {
      askingNodeWith(valueParam("retry-timeout", "30000"));
      CountDownLatch received = new CountDownLatch(1);
      CountDownLatch held = new CountDownLatch(1);
      node1.register("held", (node, args) -> {
         received.countDown();
         held.await();
         return "done by " + node;
      });
      RemoteCommand command = node2.register("held", (node, args) -> node + ":" + Arrays.toString(args));
      startNodes();
      ExecutorService caller = Executors.newSingleThreadExecutor();
      try
      {
         Future<Object> reply = caller.submit(() -> node2.executeCommandOnCoordinator(command, 25000L, "first", "second"));
         assertTrue("The coordinator has not received the command", received.await(10, TimeUnit.SECONDS));
         node1.stop();

         // The asking node is now the coordinator
         assertEquals("node2:[first, second]", reply.get(20, TimeUnit.SECONDS));
         assertEquals(List.of(25000L, 25000L), node2.timeouts);
      }
      finally
      {
         held.countDown();
         caller.shutdownNow();
      }
   }

   @Test(timeout = 90000)
   public void testACoordinatorThatDoesNotAnswerEndsTheCallAtItsLimit() throws Exception
   {
      // as by default, where a call has no limit
      askingNodeWith(valueParam("jgroups-default-timeout", "0"));
      CountDownLatch held = new CountDownLatch(1);
      File folder = Files.createTempDirectory("node").toFile();
      try
      {
         // the coordinator does not answer whether its index is ready
         recovery(node1, folder, () -> {
            held.await();
            return true;
         });
         IndexRecovery recovery2 = recovery(node2, folder);
         startNodes();

         long start = System.currentTimeMillis();
         try
         {
            // the question of the copy, which has a limit
            recovery2.checkIndexReady(30000);
            fail("A question that gets no answer must end");
         }
         catch (RepositoryException e)
         {
            long elapsed = System.currentTimeMillis() - start;
            assertTrue("Ended after " + elapsed + " ms", elapsed >= 30000 && elapsed < 60000);
         }
      }
      finally
      {
         held.countDown();
         DirectoryHelper.removeDirectory(folder);
      }
   }

   @Test(timeout = 120000)
   public void testACopyCutByTheDepartureOfTheCoordinatorIsAskedToTheNewOne() throws Exception
   {
      ports = freePorts(3);
      node1 = new Node("node1", ports[0], ports);
      node2 = new Node("node2", ports[1], ports);
      Node node3 = new Node("node3", ports[2], ports);
      File folder1 = indexFolder("of node1");
      File folder2 = indexFolder("of node2");
      File folder3 = Files.createTempDirectory("node3").toFile();
      try
      {
         recovery(node1, folder1);
         recovery(node2, folder2);
         IndexRecovery recovery3 = recovery(node3, folder3);
         startNodes(node1, node2, node3);

         assertTrue(copyAsTheCoordinatorLeaves(recovery3, node3, folder3, node2, node3).copy());

         assertArrayEquals(Files.readAllBytes(new File(folder2, "indexes").toPath()),
                           Files.readAllBytes(new File(folder3, "indexes").toPath()));
         assertArrayEquals(Files.readAllBytes(new File(folder2, "_0/data").toPath()),
                           Files.readAllBytes(new File(folder3, "_0/data").toPath()));
      }
      finally
      {
         DirectoryHelper.removeDirectory(folder1);
         DirectoryHelper.removeDirectory(folder2);
         DirectoryHelper.removeDirectory(folder3);
      }
   }

   @Test(timeout = 120000)
   public void testANodeLeftAloneByTheCoordinatorAsksNoOtherCopy() throws Exception
   {
      File folder1 = indexFolder("of node1");
      File folder2 = Files.createTempDirectory("node2").toFile();
      try
      {
         recovery(node1, folder1);
         IndexRecovery recovery2 = recovery(node2, folder2);
         startNodes();

         try
         {
            copyAsTheCoordinatorLeaves(recovery2, node2, folder2, node2).copy();
            fail("The index must then be built from the content");
         }
         catch (IOException e)
         {
            assertFalse(new File(folder2, "indexes").exists());
         }
      }
      finally
      {
         DirectoryHelper.removeDirectory(folder1);
         DirectoryHelper.removeDirectory(folder2);
      }
   }

   /**
    * An index folder whose files take more than one piece of a copy.
    */
   private static File indexFolder(String owner) throws IOException
   {
      File folder = Files.createTempDirectory("index").toFile();
      // the list of its indexes: a counter which tells the folders apart, then "_0"
      try (DataOutputStream list = new DataOutputStream(new FileOutputStream(new File(folder, "indexes"))))
      {
         list.writeInt(owner.hashCode());
         list.writeInt(1);
         list.writeUTF("_0");
      }
      byte[] data = new byte[3 * IndexRecoveryImpl.BUFFER_SIZE];
      new Random(owner.hashCode()).nextBytes(data);
      // a listed folder is taken only with an index in it
      try (Directory index = FSDirectory.open(new File(folder, "_0")))
      {
         new IndexWriter(index, new IndexWriterConfig(Version.LUCENE_36, new KeywordAnalyzer())).close();
      }
      Files.write(new File(folder, "_0/data").toPath(), data);
      return folder;
   }

   private static IndexRecoveryImpl recovery(Node node, File folder) throws Exception
   {
      return recovery(node, folder, () -> true);
   }

   private static IndexRecoveryImpl recovery(Node node, File folder, Callable<Boolean> online) throws Exception
   {
      SearchIndex handler = mock(SearchIndex.class);
      SearchManager searchManager = mock(SearchManager.class, invocation -> switch (invocation.getMethod().getName())
      {
         case "getIndexDirectory" -> folder;
         case "getWsId" -> "ws";
         case "getHandler" -> handler;
         case "isOnline" -> online.call();
         default -> Answers.RETURNS_DEFAULTS.answer(invocation);
      });
      return new IndexRecoveryImpl(node, searchManager);
   }

   /**
    * A copy during which the first node, the coordinator, leaves once the first
    * piece is received, and the others have seen it leave.
    */
   private IndexCopyFromCoordinator copyAsTheCoordinatorLeaves(IndexRecovery recovery,
                                                               Node asking,
                                                               File folder,
                                                               Node... others) throws Exception
   {
      IndexRecovery leaving = mock(IndexRecovery.class, delegatesTo(recovery));
      AtomicBoolean left = new AtomicBoolean();
      doAnswer(invocation -> {
         InputStream copy = recovery.getIndexFolderInZip();
         if (left.compareAndSet(false, true))
         {
            node1.stop();
            for (Node node : others)
            {
               for (int i = 0; i < 100 && node.memberCount() > others.length; i++)
               {
                  Thread.sleep(100);
               }
               assertEquals(others.length, node.memberCount());
            }
         }
         return copy;
      }).when(leaving).getIndexFolderInZip();
      return new IndexCopyFromCoordinator(leaving, asking, true, folder, "indexes");
   }

   private void startNodes() throws InterruptedException
   {
      startNodes(node1, node2);
   }

   private static void startNodes(Node... cluster) throws InterruptedException
   {
      for (Node node : cluster)
      {
         node.startNode();
      }
      for (Node node : cluster)
      {
         for (int i = 0; i < 100 && node.memberCount() < cluster.length; i++)
         {
            Thread.sleep(100);
         }
         assertEquals(cluster.length, node.memberCount());
      }
   }

   /**
    * Gives the second node, the one that asks, parameters of its own: before the nodes start.
    */
   private void askingNodeWith(ValueParam... extraParams)
   {
      node2 = new Node("node2", ports[1], ports, extraParams);
   }

   private static void awaitRequests(Node node, int count) throws InterruptedException
   {
      for (int i = 0; i < 200 && node.requests.get() < count; i++)
      {
         Thread.sleep(50);
      }
      assertTrue("Received " + node.requests.get() + " requests", node.requests.get() >= count);
   }

   private static void awaitReplies(Node node, int count) throws InterruptedException
   {
      for (int i = 0; i < 200 && node.timeouts.size() < count; i++)
      {
         Thread.sleep(50);
      }
      assertTrue("Got the replies of " + node.timeouts.size() + " requests", node.timeouts.size() >= count);
   }

   private void setProperty(String name, String value)
   {
      // The value before the first change, an absent one included: putIfAbsent would replace a null with a later value
      if (!formerProperties.containsKey(name))
      {
         formerProperties.put(name, System.getProperty(name));
      }
      PropertyManager.setProperty(name, value);
   }

   private static int[] freePorts(int count) throws IOException
   {
      int[] ports = new int[count];
      List<ServerSocket> sockets = new ArrayList<>();
      try
      {
         for (int i = 0; i < count; i++)
         {
            ServerSocket socket = new ServerSocket(0);
            sockets.add(socket);
            ports[i] = socket.getLocalPort();
         }
      }
      finally
      {
         for (ServerSocket socket : sockets)
         {
            socket.close();
         }
      }
      return ports;
   }

   private interface Body
   {
      Serializable run(String node, Serializable[] args) throws Throwable;
   }

   /**
    * A node of the cluster: its stack is read when it is created, with the port it binds and the ports of its peers.
    */
   private class Node extends RPCServiceImpl
   {
      private final String name;

      /**
       * The requests the node has answered
       */
      private final AtomicInteger requests = new AtomicInteger();

      /**
       * The timeouts of the requests the node has sent, each added once the replies are there
       */
      private final List<Long> timeouts = new CopyOnWriteArrayList<>();

      private volatile long retryPause = super.getUnknownCommandRetryPause();

      private Node(String name, int port, int[] ports, ValueParam... extraParams)
      {
         super(new ExoContainerContext(null, "portal"), stackParameters(name, port, ports, extraParams),
               new ConfigurationManagerImpl());
         this.name = name;
      }

      @Override
      public Object handle(Message msg) throws Exception
      {
         Object reply = super.handle(msg);
         requests.incrementAndGet();
         return reply;
      }

      @Override
      protected RspList<Object> castMessage(List<Address> dests, Message msg, boolean synchronous, long timeout)
         throws Exception
      {
         RspList<Object> replies = super.castMessage(dests, msg, synchronous, timeout);
         timeouts.add(timeout);
         return replies;
      }

      @Override
      protected long getUnknownCommandRetryPause()
      {
         return retryPause;
      }

      private RemoteCommand register(String id, Body body)
      {
         return registerCommand(new RemoteCommand()
         {
            public String getId()
            {
               return id;
            }

            public Serializable execute(Serializable[] args) throws Throwable
            {
               return body.run(name, args);
            }
         });
      }

      private void follow(Node newCoordinator)
      {
         coordinator = newCoordinator.getLocalAddress();
      }

      private void startNode()
      {
         setProperty(NODE_NAME, name);
         nodes.add(this);
         start();
      }

      private int memberCount()
      {
         List<Address> current = members;
         return current == null ? 0 : current.size();
      }
   }

   private InitParams stackParameters(String name, int port, int[] ports, ValueParam... extraParams)
   {
      StringBuilder hosts = new StringBuilder();
      for (int peer : ports)
      {
         hosts.append(hosts.length() == 0 ? "" : ",").append("127.0.0.1[").append(peer).append(']');
      }
      setProperty(PROPERTY_PREFIX + "tcp.bind_addr", "127.0.0.1");
      setProperty(PROPERTY_PREFIX + "tcp.bind_port", String.valueOf(port));
      setProperty(PROPERTY_PREFIX + "tcpping.initial_hosts", hosts.toString());
      InitParams params = new InitParams();
      params.addParameter(valueParam("jgroups-configuration", STACK));
      params.addParameter(valueParam("jgroups-cluster-name", "RPCServiceImplTest"));
      params.addParameter(valueParam("jgroups-default-timeout", "10000"));
      for (ValueParam param : extraParams)
      {
         params.addParameter(param);
      }
      return params;
   }

   private static ValueParam valueParam(String name, String value)
   {
      ValueParam param = new ValueParam();
      param.setName(name);
      param.setValue(value);
      return param;
   }
}
