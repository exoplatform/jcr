/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/ .
 */
package org.exoplatform.services.jcr.impl.core.query;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.jcr.RepositoryException;

import junit.framework.TestCase;

import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.mockito.stubbing.Answer;

/**
 * What a node that replaces its index by the coordinator's relies on: the list of
 * the indexes packed first, and a limit on its questions and on each piece.
 */
public class TestIndexRecoveryForReplacement extends TestCase
{
   private File indexDirectory;

   @Override
   protected void setUp() throws Exception
   {
      super.setUp();
      indexDirectory = Files.createTempDirectory("index-to-copy").toFile();
      writeList("_0");
      new File(indexDirectory, "_0").mkdir();
   }

   @Override
   protected void tearDown() throws Exception
   {
      DirectoryHelper.removeDirectory(indexDirectory);
      super.tearDown();
   }

   public void testAnIndexAddedWhileTheCopyIsPackedIsNotNamedInIt() throws Throwable
   {
      SearchManager searchManager = mock(SearchManager.class);
      when(searchManager.getWsId()).thenReturn("ws");
      // a flush of the coordinator adds an index right after the folder is listed
      when(searchManager.getIndexDirectory()).thenReturn(new File(indexDirectory.getPath())
      {
         @Override
         public String[] list()
         {
            String[] names = super.list();
            new File(indexDirectory, "_1").mkdir();
            writeList("_0 _1");
            return names;
         }
      });
      List<RemoteCommand> commands = new ArrayList<>();
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> {
         commands.add(invocation.getArgument(0));
         return invocation.getArgument(0);
      });
      new IndexRecoveryImpl(rpcService, searchManager);
      RemoteCommand prepare =
         commands.stream().filter(command -> command.getId().contains("-prepareIndexesForCopy-")).findFirst().orElseThrow();

      File zip = new File(System.getProperty("java.io.tmpdir"), (String)prepare.execute(new Serializable[0]));
      File received = Files.createTempDirectory("received").toFile();
      try
      {
         DirectoryHelper.uncompressDirectory(zip, received);

         assertEquals("_0", Files.readString(new File(received, "indexes").toPath()));
         assertFalse(new File(received, "_1").exists());
      }
      finally
      {
         DirectoryHelper.removeDirectory(received);
         Files.delete(zip.toPath());
      }
   }

   public void testTheQuestionsAndThePiecesHaveALimitThePackHasNone() throws Exception
   {
      Map<String, Object> limits = new HashMap<>();
      IndexRecoveryImpl recovery = recoveryFrom(coordinator(limits, new byte[]{1}));

      recovery.checkIndexReady(30000);
      try (InputStream copy = recovery.getIndexFolderInZip())
      {
         while (copy.read(new byte[10]) > 0)
         {
         }
      }
      recovery.getIndexFile("_0/segments");

      assertEquals(30000L, limits.get("checkIndexIsReady"));
      // The coordinator packs its whole index in this call
      assertEquals(Boolean.TRUE, limits.get("prepareIndexesForCopy"));
      assertEquals(60000L, limits.get("getAllIndexes"));
      assertEquals(30000L, limits.get("cleanupIndexesAfterCopy"));
      assertEquals(60000L, limits.get("getIndexFile"));
   }

   public void testAPieceThatNeverComesFailsTheCopyAfterThreeTimes() throws Exception
   {
      List<String> asked = new ArrayList<>();
      RPCService rpcService = coordinator(new HashMap<>());
      doAnswer(invocation -> {
         asked.add(((RemoteCommand)invocation.getArgument(0)).getId().split("-")[1]);
         throw new RPCException("No answer to " + asked.get(asked.size() - 1));
      }).when(rpcService).executeCommandOnCoordinator(any(), anyLong(), any(Serializable[].class));

      try
      {
         recoveryFrom(rpcService).getIndexFolderInZip();
         fail("The copy must fail");
      }
      catch (RepositoryException e)
      {
         // The copy the coordinator packed is deleted, and its failure hides nothing
         assertEquals(List.of("getAllIndexes", "getAllIndexes", "getAllIndexes", "cleanupIndexesAfterCopy"), asked);
         assertEquals("No answer to getAllIndexes", e.getCause().getMessage());
      }
   }

   private IndexRecoveryImpl recoveryFrom(RPCService rpcService) throws Exception
   {
      SearchManager searchManager = mock(SearchManager.class);
      when(searchManager.getWsId()).thenReturn("ws");
      when(searchManager.getIndexDirectory()).thenReturn(indexDirectory);
      return new IndexRecoveryImpl(rpcService, searchManager);
   }

   /**
    * The service of a node whose coordinator gives these pieces of a copy, then its
    * end, and which keeps how each command was asked: its limit, or whether its
    * answer was waited for without one.
    */
   private static RPCService coordinator(Map<String, Object> limits, byte[]... pieces) throws Exception
   {
      Deque<byte[]> left = new ArrayDeque<>(List.of(pieces));
      RPCService rpcService = mock(RPCService.class);
      when(rpcService.registerCommand(any())).thenAnswer(invocation -> invocation.getArgument(0));
      Answer<Object> answer = invocation -> {
         String command = ((RemoteCommand)invocation.getArgument(0)).getId().split("-")[1];
         limits.put(command, invocation.getArgument(1));
         return switch (command)
         {
            case "prepareIndexesForCopy" -> "copy.zip";
            case "getAllIndexes", "getIndexFile" -> left.poll();
            default -> true;
         };
      };
      when(rpcService.executeCommandOnCoordinator(any(), anyBoolean(), any(Serializable[].class))).thenAnswer(answer);
      when(rpcService.executeCommandOnCoordinator(any(), anyLong(), any(Serializable[].class))).thenAnswer(answer);
      return rpcService;
   }

   private void writeList(String names)
   {
      try
      {
         Files.writeString(new File(indexDirectory, "indexes").toPath(), names);
      }
      catch (IOException e)
      {
         throw new UncheckedIOException(e);
      }
   }
}
