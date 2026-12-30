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
package org.exoplatform.services.jcr.impl.core.query.lucene;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.Serializable;
import java.nio.file.Files;

import org.exoplatform.services.jcr.impl.core.query.IndexerIoMode;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.mockito.ArgumentCaptor;

import junit.framework.TestCase;

public class TestMultiIndexSwitchedOnAgain extends TestCase
{
   public void testAnIndexSwitchedOnAgainIsCountedWhole() throws Throwable
   {
      File folder = Files.createTempDirectory("count").toFile();
      try (RealIndexFixture fixture = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 10))
      {
         RPCService rpcService = mock(RPCService.class);
         when(fixture.searchIndex.getContext().getRPCService()).thenReturn(rpcService);
         when(fixture.searchIndex.isOnline()).thenAnswer(invocation -> fixture.index.isOnline());
         new DocNumberRecoveryFilter(fixture.searchIndex);
         ArgumentCaptor<RemoteCommand> count = ArgumentCaptor.forClass(RemoteCommand.class);
         verify(rpcService).registerCommand(count.capture());
         for (int i = 1; i <= 5; i++)
         {
            fixture.add("document" + i);
         }

         // switched off then on, as for a copy
         fixture.index.setOnline(false, false);
         assertEquals("A reader opened meanwhile holds no document", 0, fixture.index.numDocs());
         fixture.index.setOnline(true, false);

         assertEquals(Integer.valueOf(5), count.getValue().execute(new Serializable[0]));
         fixture.add("document6");
         assertEquals(Integer.valueOf(6), count.getValue().execute(new Serializable[0]));
      }
      finally
      {
         DirectoryHelper.removeDirectory(folder);
      }
   }

   public void testAReadOnlyIndexSwitchedOnAgainIsReadWhole() throws Exception
   {
      File folder = Files.createTempDirectory("count").toFile();
      try
      {
         try (RealIndexFixture writer = new RealIndexFixture(folder, IndexerIoMode.READ_WRITE, 10))
         {
            for (int i = 1; i <= 5; i++)
            {
               writer.add("document" + i);
            }
         }
         // the same folder, read as a server sharing the index reads it
         try (RealIndexFixture fixture = new RealIndexFixture(folder, IndexerIoMode.READ_ONLY, 10))
         {
            fixture.index.setOnline(false, false);
            assertEquals("A reader opened meanwhile holds no document", 0, fixture.index.numDocs());
            fixture.index.setOnline(true, false);

            assertEquals(5, fixture.index.numDocs());
         }
      }
      finally
      {
         DirectoryHelper.removeDirectory(folder);
      }
   }
}
