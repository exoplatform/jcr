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

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.zip.ZipFile;

import javax.jcr.RepositoryException;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;
import org.exoplatform.services.jcr.impl.core.query.lucene.IndexInfos;
import org.exoplatform.services.jcr.impl.core.query.lucene.OfflinePersistentIndex;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;

/**
 * Copies the index of the coordinator into the index folder of this node. A copy
 * that fails is asked again. The copy is received and unpacked aside inside the
 * index folder, where the index does not read, and moved into place only if it
 * is not cut and holds the indexes its list names.
 */
public class IndexCopyFromCoordinator
{
   /**
    * The number of tries before the index is built from the content.
    */
   static final int MAX_TRIES = 3;

   /**
    * The folder a copy is unpacked in. It is not taken for an index of the index
    * folder, whose names start with "_", and it is on the same file system.
    */
   static final String UNFINISHED = "index-recovery-coordinator.tmp";

   /**
    * The received archive of a copy, a name former versions used too.
    */
   static final String ARCHIVE = "index-recovery-coordinator.zip";

   /**
    * The file of an index folder which logs the changes not yet flushed.
    */
   private static final String REDO_LOG = "redo.log";

   private static final Log LOG = ExoLogger.getLogger("exo.jcr.component.core.IndexCopyFromCoordinator");

   private final IndexRecovery indexRecovery;

   private final RPCService rpcService;

   private final boolean remoteCalls;

   private final File indexDirectory;

   private final String namesFile;

   /**
    * How long a try that failed waits before the next one, in ms.
    */
   long retryPause = 10000;

   /**
    * @param indexRecovery gives the copy of the coordinator's index
    * @param rpcService tells whether this node has become the coordinator
    * @param remoteCalls whether the coordinator's index is switched off during a copy
    * @param indexDirectory the index folder of this node
    * @param namesFile the file of the index folder which lists its indexes
    */
   public IndexCopyFromCoordinator(IndexRecovery indexRecovery, RPCService rpcService, boolean remoteCalls,
      File indexDirectory, String namesFile)
   {
      this.indexRecovery = indexRecovery;
      this.rpcService = rpcService;
      this.remoteCalls = remoteCalls;
      this.indexDirectory = indexDirectory;
      this.namesFile = namesFile;
   }

   /**
    * Tries again after a failure: no answer to the question whether the
    * coordinator is ready, or a copy that is cut. After the first try, an answer
    * that it isn't ready is a failed try too.
    *
    * @return true once the index folder holds the copy, false when the coordinator
    *         answers at the first question that it has no index to give
    * @throws RepositoryException or IOException when the third try fails, or a
    *         try fails on a node that has become the coordinator
    */
   public boolean copy() throws RepositoryException, IOException
   {
      for (int attempt = 1;; attempt++)
      {
         try
         {
            if (indexRecovery.checkIndexReady(IndexRecoveryImpl.QUESTION_TIMEOUT))
            {
               copyOnce();
               return true;
            }
            if (attempt == 1)
            {
               return false;
            }
            throw new RepositoryException("The coordinator has no index to give yet");
         }
         catch (RepositoryException | IOException e)
         {
            if (attempt == MAX_TRIES || isCoordinator())
            {
               throw e;
            }
            LOG.warn("The try {} of {} to copy the index from the coordinator failed, another one in {} ms: {}",
               attempt, MAX_TRIES, retryPause, e.getMessage(), e);
            try
            {
               Thread.sleep(retryPause);
            }
            catch (InterruptedException interrupted)
            {
               Thread.currentThread().interrupt();
               throw e;
            }
         }
      }
   }

   /**
    * Removes what a copy cut by a stop left in the index folder.
    */
   public static void removeUnfinished(File indexDirectory)
   {
      for (String name : new String[]{ARCHIVE, UNFINISHED})
      {
         File leftover = new File(indexDirectory, name);
         try
         {
            if (leftover.exists())
            {
               DirectoryHelper.removeDirectory(leftover);
            }
         }
         catch (IOException e)
         {
            LOG.warn("What remains of an unfinished copy of an index in {} can't be removed", leftover, e);
         }
      }
   }

   private void copyOnce() throws RepositoryException, IOException
   {
      File unfinished = new File(indexDirectory, UNFINISHED);
      removeUnfinished(indexDirectory);
      if (!unfinished.mkdirs())
      {
         throw new IOException("Cannot create the folder " + unfinished + " to copy the index into");
      }
      try
      {
         if (remoteCalls)
         {
            //Switch index offline
            indexRecovery.setIndexOffline();
         }
         long start = System.currentTimeMillis();
         try
         {
            File archive = new File(indexDirectory, ARCHIVE);
            receive(archive);
            // Opening it reads its central directory, at its end: a cut archive is refused,
            // where reading entry after entry would take one cut between two entries as whole
            new ZipFile(archive).close();
            DirectoryHelper.uncompressDirectory(archive, unfinished);
            Files.delete(archive.toPath());
            checkWhole(unfinished);
            publish(unfinished);
         }
         finally
         {
            LOG.info("End transfering data from coordinator, {} seconds", (System.currentTimeMillis() - start) / 1000);
            if (remoteCalls)
            {
               //Switch index online
               indexRecovery.setIndexOnline();
            }
         }
      }
      finally
      {
         removeUnfinished(indexDirectory);
      }
   }

   private void receive(File archive) throws RepositoryException, IOException
   {
      InputStream in = indexRecovery.getIndexFolderInZip();
      try (OutputStream out = new FileOutputStream(archive))
      {
         DirectoryHelper.transfer(in, out);
      }
      finally
      {
         DirectoryHelper.safeClose(in);
      }
   }

   /**
    * The coordinator packs an index that is in use: the archive may be whole and
    * lack an index its list names, or hold its folder without the index.
    */
   private void checkWhole(File unfinished) throws IOException
   {
      if (!new File(unfinished, namesFile).isFile())
      {
         throw new IOException("The copy has no list of indexes");
      }
      IndexInfos names = new IndexInfos(namesFile);
      try (Directory directory = FSDirectory.open(unfinished))
      {
         names.setDirectory(directory);
         names.read();
      }
      for (String name : names.getNames())
      {
         // A merge of the coordinator removes the files of an index before its folder, and a
         // folder without an index would be opened as a new, empty one
         try (Directory index = FSDirectory.open(new File(unfinished, name)))
         {
            if (!IndexReader.indexExists(index))
            {
               throw new IOException("The copy lacks the index " + name + " that its list names");
            }
         }
      }
   }

   /**
    * Moves the copy into the index folder, the list of its indexes last: until it
    * is there, a start finds no index and copies again. The offline index of this
    * node, which receives the changes made meanwhile, stays as it is.
    */
   private void publish(File unfinished) throws IOException
   {
      File[] entries = unfinished.listFiles();
      if (entries == null)
      {
         throw new IOException("Cannot list the folder " + unfinished);
      }
      // false sorts before true: the list of indexes comes last
      Arrays.sort(entries, Comparator.comparing((File entry) -> entry.getName().equals(namesFile)));
      for (File entry : entries)
      {
         // a former leftover in the coordinator's folder comes with the copy, and so does its
         // redo log, which this node would replay if it stopped before logging again
         if (!Arrays.asList(OfflinePersistentIndex.NAME, ARCHIVE, UNFINISHED, REDO_LOG).contains(entry.getName()))
         {
            move(entry, new File(indexDirectory, entry.getName()));
         }
      }
   }

   void move(File source, File target) throws IOException
   {
      if (target.isDirectory())
      {
         DirectoryHelper.removeDirectory(target);
      }
      Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
   }

   private boolean isCoordinator()
   {
      try
      {
         return rpcService.isCoordinator();
      }
      catch (RPCException e)
      {
         LOG.warn("Cannot tell whether this node is the coordinator, no other copy is asked", e);
         return true;
      }
   }
}
