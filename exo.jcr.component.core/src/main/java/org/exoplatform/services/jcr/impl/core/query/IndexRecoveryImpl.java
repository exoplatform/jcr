/*
 * Copyright (C) 2003-2010 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
 */
package org.exoplatform.services.jcr.impl.core.query;

import org.exoplatform.services.jcr.config.RepositoryConfigurationException;
import org.exoplatform.services.jcr.impl.core.query.lucene.IndexInfos;
import org.exoplatform.services.jcr.impl.core.query.lucene.OfflinePersistentIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.rpc.RPCException;
import org.exoplatform.services.rpc.RPCService;
import org.exoplatform.services.rpc.RemoteCommand;
import org.exoplatform.services.rpc.TopologyChangeEvent;
import org.exoplatform.services.rpc.TopologyChangeListener;
import org.exoplatform.services.rpc.jgv3.RPCServiceImpl;

import org.apache.commons.lang3.StringUtils;
import org.jboss.util.file.Files;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.Serializable;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.jcr.RepositoryException;

/**
 * Created by The eXo Platform SAS.
 *
 * Date: 16.02.2011
 * 
 * @author <a href="mailto:anatoliy.bazko@exoplatform.com.ua">Anatoliy Bazko</a>
 * @version $Id: IndexRetrievalImpl.java 34360 2010-11-11 11:11:11Z tolusha $
 */
public class IndexRecoveryImpl implements IndexRecovery, TopologyChangeListener
{

   /**
    * Logger instance for this class.
    */
   private static final Log log = ExoLogger.getLogger("exo.jcr.component.core.IndexRecoveryImpl");

   /**
    * Buffer size.
    */
   public static final int BUFFER_SIZE = 1024 * 1024;

   /**
    * How long one request to a coordinator waits for the answer of a short question, in ms. A change of
    * coordinator starts the limit again.
    */
   static final long QUESTION_TIMEOUT = 30000;

   /**
    * How long one request to a coordinator for a piece of a copy waits, in ms. A change of coordinator
    * starts the limit again.
    */
   static final long PIECE_TIMEOUT = 60000;

   /**
    * What follows the name of the index folder in the name of a folder, beside
    * it, which holds the state of the index for a copy.
    */
   static final String STATE_FOR_A_COPY = ".index-given-";

   /**
    * Why a node whose index is being built gives no copy of it.
    */
   private static final String UNFINISHED_INDEX =
      "The indexes of this node aren't finished, it can't give a copy of them";

   /**
    * Why a node whose index is switched off for a copy refuses another switch off.
    */
   private static final String SWITCHED_OFF_INDEX =
      "The indexes of this node are already switched off for a copy, they can't be switched off for another one";

   /**
    * The service for executing commands on all nodes of cluster.
    */
   protected final RPCService rpcService;

   /**
    * Remote command responsible for getting the list of relative paths of all files from index directory.
    */
   private RemoteCommand getIndexList;


   /**
    * Remote command responsible for getting the coordinator address.
    */
   private RemoteCommand getCoordinatorAddress;

   /**
    * Remote command responsible for getting data of target file.
    */
   private RemoteCommand getIndexFile;

   /**
    * Remote command responsible for getting the whole workspace index file
    */
   private RemoteCommand getAllIndexes;
   
   /**
    * Create one single indexes zip file to prepare it to be transfered 
    */
   private RemoteCommand prepareIndexesForCopy;
   
   /**
    * Deletes indexes zip file to prepare it to be transfered 
    */
   private RemoteCommand cleanupIndexesAfterCopy;
   
   /**
    * List of compressed index folders to send to coordinators
    */
   private List<File> indexesZipFiles = Collections.synchronizedList(new ArrayList<>());

   private final AtomicInteger copiesBeingPrepared = new AtomicInteger();

   /**
    * How many times a piece of a copy is asked before the copy fails.
    */
   static final int PIECE_TRIES = 3;

   /**
    * How often the wait for the coordinator to prepare a copy is told, in ms.
    */
   long preparationNoticePeriod = 300000;

   /**
    * Remote command to switch index between RO/RW state.
    */
   private RemoteCommand changeIndexMode;

   /**
    * Remote command to check if index can be retrieved.
    */
   private RemoteCommand checkIndexReady;

   /**
    * Remote command to check if node responsible for set index online leave the cluster. 
    */
   private RemoteCommand requestForResponsibleToSetIndexOnline;

   /**
    * Indicates that node keep responsible to set index online.
    */
   protected Boolean isResponsibleToSetIndexOnline = false;

   /**
    * Indicates that no remote call has switched the index off. An index that is
    * offline while this is set isn't a finished one: it is being built
    */
   protected volatile Boolean isOnline = true;

   protected final SearchManager searchManager;

   /**
    * Constructor IndexRetrieveImpl.
    * 
    * @throws RepositoryConfigurationException 
    */
   public IndexRecoveryImpl(RPCService rpcService, final SearchManager searchManager)
      throws RepositoryConfigurationException
   {
      this.rpcService = rpcService;
      this.searchManager = searchManager;

      final String commandSuffix = searchManager.getWsId() + "-" + (searchManager.parentSearchManager == null);
      final File indexDirectory = searchManager.getIndexDirectory();

      changeIndexMode = rpcService.registerCommand(new RemoteCommand()
      {
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-changeIndexMode-" + commandSuffix;
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            switchIndex((Boolean)args[0]);
            return null;
         }
      });

      getIndexList = rpcService.registerCommand(new RemoteCommand()
      {
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-getIndexList-" + commandSuffix;
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            int indexDirLen = indexDirectory.getAbsolutePath().length();

            ArrayList<String> result = new ArrayList<String>();
            for (File file : DirectoryHelper.listFiles(indexDirectory))
            {
               if (!file.isDirectory())
               {
                  // if parent directory is not "offline" then add this file. Otherwise skip it.
                  if (!file.getParent().endsWith(OfflinePersistentIndex.NAME))
                  {
                     result.add(file.getAbsolutePath().substring(indexDirLen));
                  }
               }
            }
            return result;
         }
      });

      getIndexFile = rpcService.registerCommand(new RemoteCommand()
      {
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-getIndexFile-" + commandSuffix;
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            String filePath = (String)args[0];
            long offset = (Long)args[1];

            RandomAccessFile file = new RandomAccessFile(new File(indexDirectory, filePath), "r");
            try
            {
               file.seek(offset);
               byte[] buffer = new byte[BUFFER_SIZE];
               int len = file.read(buffer);
               if (len == -1)
               {
                  return null;
               }
               else
               {
                  byte[] data = new byte[len];
                  System.arraycopy(buffer, 0, data, 0, len);

                  return data;
               }
            }
            finally
            {
               try
               {
                  file.close();
               }
               catch (IOException e)
               {
                  log.debug("Could not close the file", e);
               }
            }
         }
      });

      prepareIndexesForCopy = rpcService.registerCommand(new RemoteCommand() {
        public String getId() {
          return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-prepareIndexesForCopy-" + commandSuffix;
        }
  
        public Serializable execute(Serializable[] args) throws Throwable {
          if (!searchManager.isOnline() && IndexRecoveryImpl.this.isOnline) {
            log.info("No copy of the indexes of the workspace {} is given, they aren't finished on this node",
                     searchManager.getWsId());
            throw new IllegalStateException(UNFINISHED_INDEX);
          }
          copiesBeingPrepared.incrementAndGet();
          boolean counted = true;
          try {
            File state = fixStateOfTheIndex(indexDirectory);
            if (state == null) {
              // The live folder is packed, the copy stays counted until it is
              flushBeforeCopy();
              return pack(indexDirectory);
            }
            try {
              // The state is taken: the marks of the queue can be written while it is packed
              copiesBeingPrepared.decrementAndGet();
              counted = false;
              return pack(state);
            } finally {
              removeFolder(state);
            }
          } finally {
            if (counted) {
              copiesBeingPrepared.decrementAndGet();
            }
          }
        }
      });

      cleanupIndexesAfterCopy = rpcService.registerCommand(new RemoteCommand() {
        public String getId() {
          return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-cleanupIndexesAfterCopy-" + commandSuffix;
        }
  
        public Serializable execute(Serializable[] args) throws Throwable {
          String fileName = (String) args[0];
          File indexesZipFile = indexesZipFiles.stream().filter(file -> file.getName().equals(fileName)).findFirst().orElse(null);
          if (indexesZipFile == null || !indexesZipFile.exists()) {
            return false;
          }
          try {
            if (!Files.delete(indexesZipFile)) {
              indexesZipFile.deleteOnExit();
            }
            return true;
          } catch (Exception e) {
            log.debug("Could not delete file {}", indexesZipFile, e);
            indexesZipFile.deleteOnExit();
          } finally {
            indexesZipFiles.remove(indexesZipFile);
          }
          return false;
        }
      });

      getAllIndexes = rpcService.registerCommand(new RemoteCommand() {
        public String getId() {
          return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-getAllIndexes-" + commandSuffix;
        }
  
        public Serializable execute(Serializable[] args) throws Throwable {
          String fileName = (String) args[0];
          long offset = (Long) args[1];
          File indexesZipFile = indexesZipFiles.stream().filter(file -> file.getName().equals(fileName)).findFirst().orElse(null);
          if (indexesZipFile == null) {
            return new byte[0];
          }
  
          RandomAccessFile file = new RandomAccessFile(indexesZipFile, "r");
          try {
            file.seek(offset);
            byte[] buffer = new byte[BUFFER_SIZE];
            int len = file.read(buffer);
            if (len == -1) {
              return null;
            } else {
              byte[] data = new byte[len];
              System.arraycopy(buffer, 0, data, 0, len);
              return data;
            }
          } finally {
            try {
              file.close();
            } catch (IOException e) {
              log.debug("Could not close the file", e);
            }
          }
        }
      });

      getCoordinatorAddress = rpcService.registerCommand(new RemoteCommand()
      {
         @Override
         public Serializable execute(Serializable[] serializables) throws Throwable
         {
           return ((RPCServiceImpl) rpcService).getHostAddress();
         }

         @Override
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-getCoordinatorAddress-" + commandSuffix;
         }
      });

      requestForResponsibleToSetIndexOnline = rpcService.registerCommand(new RemoteCommand()
      {

         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-requestForResponsibleToSetIndexOnline-"
               + commandSuffix;
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            return isResponsibleToSetIndexOnline;
         }
      });

      checkIndexReady = rpcService.registerCommand(new RemoteCommand()
      {
         public String getId()
         {
            return "org.exoplatform.services.jcr.impl.core.query.IndexRecoveryImpl-checkIndexIsReady-" + commandSuffix;
         }

         public Serializable execute(Serializable[] args) throws Throwable
         {
            // if index is currently online, then it can be retrieved 
            return searchManager.isOnline();
         }
      });

      rpcService.registerTopologyChangeListener(this);
   }

   /**
    * Fixes the state of the index in a folder beside the index folder.
    *
    * @return that folder, or null when the live index folder is to be packed: this
    *         node doesn't write the index, or its state can't be fixed beside it
    */
   private File fixStateOfTheIndex(File indexDirectory) throws IOException
   {
      if (!(searchManager.getHandler() instanceof SearchIndex searchIndex) || searchIndex.getIndex() == null)
      {
         return null;
      }
      File state = null;
      boolean fixed = false;
      try
      {
         state = java.nio.file.Files.createTempDirectory(indexDirectory.getAbsoluteFile().getParentFile().toPath(),
                                                          indexDirectory.getName() + STATE_FOR_A_COPY)
                                    .toFile();
         fixed = searchIndex.getIndex().fixState(state);
      }
      catch (NoSuchFileException e)
      {
         // A file of the index is missing: a fault of the index, not of the file system
         throw e;
      }
      catch (FileSystemException | UnsupportedOperationException e)
      {
         log.warn("The state of the index of the workspace {} can't be fixed beside it, its live folder is packed "
                  + "for the copy: {}", searchManager.getWsId(), e.toString());
      }
      finally
      {
         if (!fixed && state != null)
         {
            removeFolder(state);
         }
      }
      return fixed ? state : null;
   }

   /**
    * Packs a folder holding an index into an archive of the temporary folder.
    *
    * @return the name of the archive
    */
   String pack(File folder) throws IOException
   {
      File indexesZipFile = File.createTempFile("jcr", "indexes");
      boolean packed = false;
      try
      {
         // The list of indexes first: in a live folder, an index added while the rest is
         // packed isn't named by the copy, which would be refused for lacking it
         DirectoryHelper.compressDirectory(folder, indexesZipFile, IndexInfos.DEFALUT_NAME);
         indexesZipFiles.add(indexesZipFile);
         packed = true;
         return indexesZipFile.getName();
      }
      finally
      {
         // No node knows its name to ask for its removal
         if (!packed && !indexesZipFile.delete())
         {
            log.warn("The partial copy {} of the indexes can't be removed", indexesZipFile);
         }
      }
   }

   /**
    * Removes the folders holding the state of the index for a copy which a stop of
    * the server left beside the index folder. To call once per start of the
    * workspace, before a node can ask a copy: later, a copy being packed may hold
    * one.
    */
   static void removeLeftStates(File indexDirectory)
   {
      File[] left = indexDirectory.getAbsoluteFile()
                                  .getParentFile()
                                  .listFiles((parent, name) -> name.startsWith(indexDirectory.getName() + STATE_FOR_A_COPY));
      if (left != null)
      {
         for (File state : left)
         {
            removeFolder(state);
         }
      }
   }

   private static void removeFolder(File folder)
   {
      try
      {
         DirectoryHelper.removeDirectory(folder);
      }
      catch (IOException | RuntimeException e)
      {
         // a folder that can't be read fails at its listing: this never costs a start, nor a copy
         log.warn("The folder {} of a copy of the indexes can't be removed", folder, e);
      }
   }

   /**
    * Switches the index off for a copy, or on again after it. One switch at a
    * time: a switch off waits for a switch on in progress, instead of finding the
    * index still offline. And one copy at a time: the end of a copy switches the
    * index on, so a second copy is refused rather than left to go on under it
    */
   private synchronized void switchIndex(boolean on) throws IOException
   {
      if (on)
      {
         // Only an index a call has switched off is switched on: one being built,
         // as on a node that has become the coordinator meanwhile, stays offline
         if (!isOnline)
         {
            searchManager.setOnline(true, false, false);
            isOnline = true;
         }
      }
      else if (searchManager.isOnline())
      {
         // Set before the switch, which a request for a copy sees at once
         isOnline = false;
         boolean switched = false;
         try
         {
            searchManager.setOnline(false, false, false);
            switched = true;
         }
         finally
         {
            if (!switched)
            {
               isOnline = true;
            }
         }
      }
      else
      {
         // Offline already: the index is being built, or a copy has switched it off and
         // will switch it on. With the rsync strategy, nothing else would refuse the copy
         throw new IllegalStateException(isOnline ? UNFINISHED_INDEX : SWITCHED_OFF_INDEX);
      }
   }

   /**
    * {@inheritDoc}
    */
   @SuppressWarnings("unchecked")
   public List<String> getIndexList() throws RepositoryException
   {
      try
      {
         return (List<String>)rpcService.executeCommandOnCoordinator(getIndexList, true);
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
   }

   @Override
   public String getCoordinatorAddress() throws RepositoryException
   {
      // Asked by the rsync strategy, which has no second try: as long as a synchronous call waits
      return askCoordinatorAddress(null);
   }

   /**
    * @param limit how long one request to a coordinator waits for the answer in ms, a change of coordinator
    *         starting it again; null to wait as long as a synchronous call does
    */
   private String askCoordinatorAddress(Long limit) throws RepositoryException
   {
      try
      {
         if(!(rpcService instanceof RPCServiceImpl))
         {
            throw new RepositoryException("failed get coordinator address");
         }
         String address = (String) (limit == null ? rpcService.executeCommandOnCoordinator(getCoordinatorAddress, true)
            : rpcService.executeCommandOnCoordinator(getCoordinatorAddress, limit.longValue()));
         if(address == null)
         {
            throw new RepositoryException("Error to get coordinator address. Unsupported address object");
         }
         return address;
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
   }

   /**
    * {@inheritDoc}
    */
   public void setIndexOffline() throws RepositoryException
   {
      boolean switchedOff = false;
      try
      {
         isResponsibleToSetIndexOnline = true;
         rpcService.executeCommandOnCoordinator(changeIndexMode, true, false);
         switchedOff = true;
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
      finally
      {
         if (!switchedOff)
         {
            // This node has nothing to switch back on, which a new coordinator may then do
            isResponsibleToSetIndexOnline = false;
         }
      }
   }

   /**
    * {@inheritDoc}
    */
   public void setIndexOnline() throws RepositoryException
   {
      if (!isResponsibleToSetIndexOnline)
      {
         // This node has switched no index off, or has already switched it back on: the
         // coordinator's may be off for the copy of another node
         return;
      }
      try
      {
         rpcService.executeCommandOnCoordinator(changeIndexMode, true, true);
         isResponsibleToSetIndexOnline = false;
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
   }

   /**
    * {@inheritDoc}
    */
   public InputStream getIndexFile(String filePath) throws RepositoryException
   {
      try
      {
         return new RemoteInputStream(filePath);
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
   }

   /**
    * {@inheritDoc}
    */
   @Override
   public boolean isPreparingACopy()
   {
      // switched off by a call, the index lacks the changes made meanwhile
      return copiesBeingPrepared.get() > 0 || !isOnline;
   }

   /**
    * Writes the volatile index to the index's files, which the copy is made of:
    * the copy then holds every change this node applied, its queries' state.
    */
   void flushBeforeCopy() throws IOException
   {
      QueryHandler handler = searchManager.getHandler();
      if (!(handler instanceof SearchIndex searchIndex) || searchIndex.getIndex() == null
         || searchIndex.getIndexerIoModeHandler().getMode() != IndexerIoMode.READ_WRITE)
      {
         return;
      }
      // A failure refuses the copy: the node that asked for it indexes its
      // workspace itself rather than receive a copy its queue marks overstate
      searchIndex.getIndex().flush();
   }

    @Override
    public InputStream getIndexFolderInZip() throws RepositoryException {
      try {
        return new RemoteInputStream(true);
      } catch (RPCException e) {
        throw new RepositoryException(e);
      }
    }

   /**
    * @see org.exoplatform.services.jcr.impl.core.query.IndexRecovery#checkIndexReady()
    */
   public boolean checkIndexReady() throws RepositoryException
   {
      // Asked by the rsync strategy, which has no second try: as long as a synchronous call waits
      return askWhetherIndexReady(null);
   }

   /**
    * {@inheritDoc}
    */
   public boolean checkIndexReady(long timeout) throws RepositoryException
   {
      return askWhetherIndexReady(timeout);
   }

   /**
    * @param limit how long one request to a coordinator waits for the answer in ms, a change of coordinator
    *         starting it again; null to wait as long as a synchronous call does
    */
   private boolean askWhetherIndexReady(Long limit) throws RepositoryException
   {
      try
      {
         Object ready = limit == null ? rpcService.executeCommandOnCoordinator(checkIndexReady, true)
            : rpcService.executeCommandOnCoordinator(checkIndexReady, limit.longValue());
         return Boolean.TRUE.equals(ready);
      }
      catch (SecurityException e)
      {
         throw new RepositoryException(e);
      }
      catch (RPCException e)
      {
         throw new RepositoryException(e);
      }
   }

   /**
    * Asks the coordinator for a copy of its indexes. It flushes and packs the
    * whole index in this one call, which has no limit: the wait is told instead.
    */
   private String prepareCopy() throws RPCException
   {
      String coordinator = coordinatorName();
      log.info("The coordinator {} prepares a copy of the index of the workspace {}", coordinator,
         searchManager.getWsId());
      long start = System.currentTimeMillis();
      ScheduledExecutorService notices = Executors.newSingleThreadScheduledExecutor(task -> {
         Thread thread = new Thread(task, "IndexCopyNotice-" + searchManager.getWsId());
         thread.setDaemon(true);
         return thread;
      });
      notices.scheduleAtFixedRate(() -> stillPreparing(coordinator, System.currentTimeMillis() - start),
         preparationNoticePeriod, preparationNoticePeriod, TimeUnit.MILLISECONDS);
      try
      {
         return (String)rpcService.executeCommandOnCoordinator(prepareIndexesForCopy, true);
      }
      finally
      {
         notices.shutdownNow();
      }
   }

   void stillPreparing(String coordinator, long elapsed)
   {
      log.warn("The coordinator {} still prepares the copy of the index of the workspace {}, after {} minutes",
         coordinator, searchManager.getWsId(), elapsed / 60000);
   }

   private String coordinatorName()
   {
      try
      {
         return askCoordinatorAddress(QUESTION_TIMEOUT);
      }
      catch (RepositoryException e)
      {
         log.debug("The address of the coordinator is unknown", e);
         return "(address unknown)";
      }
   }

   /**
    * Asks the coordinator to delete a copy of its indexes that won't be read.
    */
   private void removeCopy(String fileName)
   {
      try
      {
         rpcService.executeCommandOnCoordinator(cleanupIndexesAfterCopy, QUESTION_TIMEOUT, fileName);
      }
      catch (RPCException | SecurityException e)
      {
         log.warn("The coordinator may keep the copy {} of its indexes", fileName, e);
      }
   }

   /**
    * Allows to read data from remote machine.
    */
   class RemoteInputStream extends InputStream
   {
      private String filePath;

      private long fileOffset = 0;

      private boolean allIndexData = false;

      private int bufferOffset = 0;

      private byte[] buffer;

      RemoteInputStream(boolean allIndexData) throws SecurityException, RPCException
      {
         this.allIndexData = allIndexData;
         if (this.allIndexData) {
           this.filePath = prepareCopy();
           if (rpcService.isCoordinator()) {
             // The coordinator has left: this node has prepared a copy of its own index
             removeCopy(filePath);
             throw new RPCException("The coordinator has left the cluster while it prepared the copy of its indexes");
           }
         }
         try
         {
            readNext();
         }
         catch (RPCException e)
         {
            // No stream is given to close, which would ask to delete the copy
            if (allIndexData)
            {
               removeCopy(filePath);
            }
            throw e;
         }
      }

      RemoteInputStream(String filePath) throws SecurityException, RPCException
      {
        this.filePath = filePath;
        readNext();
      }

      /**
       * {@inheritDoc}
       */
      @Override
      public int read() throws IOException
      {
         throw new UnsupportedOperationException("RemoteStream.read() method is not supported");
      }

      /**
       * {@inheritDoc}
       */
      @Override
      public int available() throws IOException
      {
         return buffer == null ? 0 : buffer.length - bufferOffset;
      }

      /**
       * {@inheritDoc}
       */
      @Override
      public int read(byte b[]) throws IOException
      {
         if (buffer == null)
         {
            return -1;
         }
         else if (available() == 0)
         {
            try
            {
               readNext();

               if (buffer == null)
               {
                  return -1;
               }
            }
            catch (SecurityException | RPCException e) {
              throw new IOException(e);
            }
         }

         int len = Math.min(b.length, available());
         System.arraycopy(buffer, bufferOffset, b, 0, len);
         bufferOffset += len;

         return len;
      }

      /**
       * {@inheritDoc}
       */
      @Override
      public int read(byte b[], int off, int len) throws IOException {
         throw new UnsupportedOperationException(
            "RemoteStream.read(byte b[], int off, int len) method is not supported");
      }

      private void readNext() throws RPCException {
        if (this.allIndexData) {
          this.buffer = askPiece(getAllIndexes);
          if (buffer != null && buffer.length == 0 || buffer == null && fileOffset == 0) {
            // A copy is never empty. A node that has not prepared it answers an empty piece,
            // one that is closing answers null, which ends a copy only after a piece
            throw new RPCException("The coordinator gives nothing of the copy of the indexes " + filePath
                + ", it doesn't hold it or it is leaving the cluster");
          }
        } else if (StringUtils.isNotBlank(filePath)) {
          this.buffer = askPiece(getIndexFile);
        }
  
        if (buffer != null) {
          this.fileOffset += this.buffer.length;
          this.bufferOffset = 0;
        }
      }

      /**
       * Asks for the piece at the current offset, again when no answer comes: the
       * call only reads, and a new copy would start from the beginning.
       */
      private byte[] askPiece(RemoteCommand command) throws RPCException {
        for (int attempt = 1;; attempt++) {
          try {
            return (byte[]) rpcService.executeCommandOnCoordinator(command, PIECE_TIMEOUT, filePath, fileOffset);
          } catch (RPCException e) {
            if (attempt == PIECE_TRIES) {
              throw e;
            }
            log.warn("A piece of {} didn't come from the coordinator, it is asked again: {}", filePath, e.getMessage());
          }
        }
      }

      @Override
      public void close() throws IOException {
        super.close();
        if (this.allIndexData) {
          try {
            rpcService.executeCommandOnCoordinator(cleanupIndexesAfterCopy, QUESTION_TIMEOUT, filePath);
          } catch (RPCException e) {
            throw new IOException("Error cleaning recovered file index from coordinator", e);
          }
        }
      }
   }

   /**
    * {@inheritDoc}
    */
   public void onChange(TopologyChangeEvent event)
   {
      try
      {
         if (rpcService.isCoordinator() && !isOnline)
         {
            new Thread()
            {
               @Override
               public synchronized void run()
               {
                  try
                  {
                     List<Object> results =
                        rpcService.executeCommandOnAllNodes(requestForResponsibleToSetIndexOnline, true);

                     for (Object result : results)
                     {
                        if (result instanceof Boolean)
                        {
                           if ((Boolean)result)
                           {
                              return;
                           }
                        }
                        else
                        {
                           log.error("Result is not an instance of Boolean" + result);
                        }
                     }
                     // node which was responsible for resuming leave the cluster, so resume component
                     log
                        .error("Node responsible for setting index back online seems to leave the cluster. Setting back online.");
                     switchIndex(true);
                  }
                  catch (SecurityException e1)
                  {
                     log.error("You haven't privileges to execute remote command", e1);
                  }
                  catch (RPCException e1)
                  {
                     log.error("Exception during command execution", e1);
                  }
                  catch (IOException e2)
                  {
                     log.error("Exception during setting index back online", e2);
                  }
               }
            }.start();
         }
      }
      catch (RPCException e)
      {
         log.error("Can't check if node coordinator or not.");
      }
   }

   /**
    * {@inheritDoc}
    */
   public void close()
   {
      rpcService.unregisterCommand(changeIndexMode);
      rpcService.unregisterCommand(getIndexList);
      rpcService.unregisterCommand(getCoordinatorAddress);
      rpcService.unregisterCommand(getIndexFile);
      rpcService.unregisterCommand(requestForResponsibleToSetIndexOnline);
      rpcService.unregisterCommand(checkIndexReady);

      rpcService.unregisterTopologyChangeListener(this);
   }

}
