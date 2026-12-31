/*
 * Copyright (C) 2011 eXo Platform SAS.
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
package org.exoplatform.services.jcr.impl.dataflow.persistent.cache.infinispan;

import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.commons.utils.QName;
import org.exoplatform.container.configuration.ConfigurationManagerImpl;
import org.exoplatform.services.jcr.access.AccessControlEntry;
import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.config.CacheEntry;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.dataflow.ItemState;
import org.exoplatform.services.jcr.dataflow.ItemStateChangesLog;
import org.exoplatform.services.jcr.dataflow.PlainChangesLog;
import org.exoplatform.services.jcr.dataflow.PlainChangesLogImpl;
import org.exoplatform.services.jcr.dataflow.TransactionChangesLog;
import org.exoplatform.services.jcr.dataflow.persistent.MandatoryItemsPersistenceListener;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedNodeData;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedPropertyData;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache.StorageAccess;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCacheListener;
import org.exoplatform.services.jcr.datamodel.InternalQName;
import org.exoplatform.services.jcr.datamodel.ItemData;
import org.exoplatform.services.jcr.datamodel.ItemType;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.PropertyData;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.datamodel.ValueData;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.core.itemfilters.PatternQPathEntry;
import org.exoplatform.services.jcr.impl.core.itemfilters.PatternQPathEntryFilter;
import org.exoplatform.services.jcr.impl.core.itemfilters.QPathEntryFilter;
import org.exoplatform.services.jcr.impl.dataflow.persistent.ACLHolder;
import org.exoplatform.services.jcr.impl.dataflow.persistent.CacheableWorkspaceDataManager;
import org.exoplatform.services.jcr.impl.dataflow.persistent.ChangedSizeHandler;
import org.exoplatform.services.jcr.impl.dataflow.persistent.SimplePersistedSize;
import org.exoplatform.services.jcr.impl.dataflow.persistent.TestWorkspaceStorageCacheInClusterMode;
import org.exoplatform.services.jcr.impl.dataflow.persistent.WorkspacePersistentDataManager;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.ISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.TesterISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.dataflow.session.TransactionableResourceManager;
import org.exoplatform.services.jcr.impl.dataflow.session.TransactionableResourceManagerListener;
import org.exoplatform.services.jcr.impl.storage.SystemDataContainerHolder;
import org.exoplatform.services.jcr.infinispan.ISPNCacheFactory;
import org.exoplatform.services.jcr.storage.WorkspaceStorageConnection;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import javax.jcr.PropertyType;
import javax.jcr.RepositoryException;

import jakarta.transaction.Status;
import jakarta.transaction.Synchronization;
import jakarta.transaction.Transaction;
import jakarta.transaction.TransactionManager;

/**
 * @author <a href="mailto:nfilotto@exoplatform.com">Nicolas Filotto</a>
 * @version $Id$
 *
 */
public class TestISPNCacheWorkspaceStorageCacheInClusterMode extends TestWorkspaceStorageCacheInClusterMode<ISPNCacheWorkspaceStorageCache>
{

   private static final String REPLICATED = "jar:/conf/standalone/cluster/test-infinispan-config.xml";

   private static final String INVALIDATED = "jar:/conf/standalone/cluster/test-infinispan-config-invalidation.xml";

   public ISPNCacheWorkspaceStorageCache getCacheImpl() throws Exception
   {
      return getCacheImpl(REPLICATED);
   }

   /**
    * The cache manager of each cache, as the factory holds it
    */
   @SuppressWarnings("rawtypes")
   private final Map<ISPNCacheWorkspaceStorageCache, Map> cacheManagers =
      new IdentityHashMap<ISPNCacheWorkspaceStorageCache, Map>();

   @SuppressWarnings("rawtypes")
   private static Map cacheManagersOfTheFactory() throws ReflectiveOperationException
   {
      Field singletonField = ISPNCacheFactory.class.getDeclaredField("CACHE_MANAGERS");
      singletonField.setAccessible(true);
      return (Map)singletonField.get(null);
   }

   @SuppressWarnings({"rawtypes", "unchecked"})
   private ISPNCacheWorkspaceStorageCache getCacheImpl(String configuration) throws Exception
   {
      // Clear the Cache Factory to avoid getting several times the same cache
      Map map = cacheManagersOfTheFactory();
      Map backupMap = new HashMap(map);
      map.clear();
      ArrayList<SimpleParameterEntry> list = new ArrayList<SimpleParameterEntry>();
      list.add(new SimpleParameterEntry(ISPNCacheFactory.INFINISPAN_CONFIG, configuration));
      list.add(new SimpleParameterEntry("infinispan-cluster-name", "TestISPNCacheWorkspaceStorageCacheInClusterMode"));
      list.add(new SimpleParameterEntry("jgroups-configuration", "jar:/conf/standalone/cluster/flush-udp.xml"));
      
      CacheEntry entry = new CacheEntry(list);
      entry.setEnabled(true);
      WorkspaceEntry workspaceEntry = new WorkspaceEntry();
      workspaceEntry.setCache(entry);
      workspaceEntry.setUniqueName("MyWorkspace");
      try
      {
         ISPNCacheWorkspaceStorageCache cache =
            new ISPNCacheWorkspaceStorageCache(workspaceEntry, new ConfigurationManagerImpl());
         cacheManagers.put(cache, new HashMap(map));
         return cache;
      }
      finally
      {
         map.clear();
         map.putAll(backupMap);
      }
   }
   
   /**
    * A folder gets its first permission entries on a server and is replicated to another one, whose cache did not hold
    * it: the ACL of a file below it, read there by its identifier, has these entries.
    */
   public void testACLBelowAFolderReplicatedWithItsOwnEntries() throws Exception
   {
      AccessControlList folderAcl = new AccessControlList("topOwner", aclEntries("folderEntry"));
      inTwoServers(REPLICATED, (storage, server1, server2) -> {
         InternalQName[] privilegeable = {Constants.EXO_PRIVILEGEABLE};
         storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, privilegeable, new AccessControlList(null,
            folderAcl.getPermissionEntries()));

         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(new ItemState(node(FOLDER_ID, FOLDER_PATH, TOP_ID, privilegeable, folderAcl),
            ItemState.MIXIN_CHANGED, false, null));
         log.add(ItemState.createAddedState(new PersistedPropertyData(FOLDER_ID + "-permissions", QPath.makeChildPath(
            FOLDER_PATH, Constants.EXO_PERMISSIONS), FOLDER_ID, 1, PropertyType.STRING, true,
            new ArrayList<ValueData>(), new SimplePersistedSize(0))));
         server1.getCache().onSaveItems(new TransactionChangesLog(log));

         assertEquals("ACL of the file", folderAcl.dump(), ((NodeData)server2.getItemData(FILE_ID)).getACL().dump());
      });
   }

   /**
    * A folder that inherits its whole ACL is replicated to another server: the ACL of a file below it, read there by its
    * identifier, is computed without reading the folder.
    */
   public void testACLBelowAFolderReplicatedWithoutItsOwnEntries() throws Exception
   {
      inTwoServers(REPLICATED, (storage, server1, server2) -> {
         WorkspaceStorageCache cache2 = server2.getCache();
         NodeData folder = node(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], TOP_ACL);
         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(ItemState.createAddedState(folder));
         server1.getCache().onSaveItems(new TransactionChangesLog(log));
         assertNotNull("The folder is replicated", cache2.get(FOLDER_ID));
         cache2.remove(FOLDER_ID, folder);

         assertEquals("ACL of the file", TOP_ACL.dump(), ((NodeData)server2.getItemData(FILE_ID)).getACL().dump());
         assertEquals("Nodes read from the storage", Arrays.asList(FILE_ID, TOP_ID), storage.reads);
      });
   }

   /**
    * A server holds a file whose folder another one changes: each way to read the file gives the ACL of the storage,
    * from the storage, then from the cache once the pass in the background is done.
    */
   public void testACLOfAFileWhoseFolderChanges() throws Exception
   {
      inEachMode(this::assertACLOfAFileWhoseFolderChanges);
   }

   private void assertACLOfAFileWhoseFolderChanges(NodeStorage storage, CacheableWorkspaceDataManager server1,
      CacheableWorkspaceDataManager server2) throws Exception
   {
      for (Map.Entry<String, FileRead> way : READS.entrySet())
      {
         for (CacheableWorkspaceDataManager reader : new CacheableWorkspaceDataManager[]{server1, server2})
         {
            String message = "ACL of the file read " + way.getKey() + " on server " + (reader == server1 ? 1 : 2);
            String former = way.getValue().read(reader).getACL().dump();
            assertTrue("The file is cached", TesterISPNCacheWorkspaceStorageCache.hasInMemory(reader.getCache(),
               FILE_ID));

            AccessControlList folderAcl = changeFolder(storage, server1);
            assertFalse(message + " before the change", folderAcl.dump().equals(former));
            assertEquals(message, folderAcl.dump(), way.getValue().read(reader).getACL().dump());

            for (CacheableWorkspaceDataManager server : new CacheableWorkspaceDataManager[]{server1, server2})
            {
               TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
            }
            assertEquals(message + " after the pass", folderAcl.dump(), way.getValue().read(reader).getACL().dump());
            storage.reads.clear();
            assertEquals(message + " from the cache", folderAcl.dump(), way.getValue().read(reader).getACL().dump());
            assertEquals("Reads of the storage " + way.getKey(), Collections.emptyList(), storage.reads);

            ((ISPNCacheWorkspaceStorageCache)server1.getCache()).clean();
            ((ISPNCacheWorkspaceStorageCache)server2.getCache()).clean();
         }
      }
   }

   /**
    * A read of the file begun before the change of its folder, on the server that saves or on the other one, ends after
    * it: the next read gives the ACL of the storage, whether the pass in the background ran meanwhile or not.
    */
   public void testReadOfAFileBegunBeforeTheChangeOfItsFolder() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         for (Map.Entry<String, FileRead> way : READS.entrySet())
         {
            for (CacheableWorkspaceDataManager reader : new CacheableWorkspaceDataManager[]{server1, server2})
            {
               for (boolean pass : new boolean[]{false, true})
               {
                  assertACLAfterAReadDuringTheChange(storage, server1, reader, way.getValue(), pass, "Read "
                     + way.getKey() + " on server " + (reader == server1 ? 1 : 2) + (pass ? " with a pass" : ""));
               }
            }
         }
      });
   }

   private void assertACLAfterAReadDuringTheChange(NodeStorage storage, CacheableWorkspaceDataManager saver,
      CacheableWorkspaceDataManager reader, FileRead read, boolean pass, String message) throws Exception
   {
      WorkspaceStorageCache cache = reader.getCache();
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      ((ISPNCacheWorkspaceStorageCache)cache).clean();
      reader.getItemData(FOLDER_ID);
      assertNotNull(message + ", the folder is cached", cache.get(FOLDER_ID));
      AccessControlList[] folderAcl = new AccessControlList[1];
      storage.duringNextRead = () -> {
         folderAcl[0] = changeFolder(storage, saver);
         if (pass)
         {
            TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
         }
      };
      read.read(reader);
      assertNotNull(message + ", the folder is changed during the read", folderAcl[0]);
      assertFalse(message + ", what the read gives is not cached", TesterISPNCacheWorkspaceStorageCache.hasInMemory(
         cache, FILE_ID));

      assertEquals(message, folderAcl[0].dump(), read.read(reader).getACL().dump());
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      assertEquals(message + ", after its end", folderAcl[0].dump(), read.read(reader).getACL().dump());
   }

   /**
    * The first read of a transaction, even one that caches nothing, counts until the end of the transaction, which may
    * give the same state later.
    */
   public void testReadInATransactionCountsUntilItsEnd() throws Exception
   {
      assertReadCountsUntilTheEndOfItsTransaction(server -> server.getItemData(FILE_ID));
      assertReadCountsUntilTheEndOfItsTransaction(server -> server.getLastOrderNumber(node(FOLDER_ID, FOLDER_PATH,
         TOP_ID, new InternalQName[0], TOP_ACL)));
   }

   private void assertReadCountsUntilTheEndOfItsTransaction(StorageRead firstRead) throws Exception
   {
      inTwoServers(REPLICATED, (storage, server1, server2) -> {
         WorkspaceStorageCache cache2 = server2.getCache();
         NodeData file = (NodeData)server2.getItemData(FILE_ID);
         ((ISPNCacheWorkspaceStorageCache)cache2).clean();
         TransactionManager transactions = ((ISPNCacheWorkspaceStorageCache)cache2).getTransactionManager();
         transactions.begin();
         try
         {
            firstRead.read(server2);
            inAnotherThread(() -> changeFolder(storage, server1));
            TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache2);
            cache2.put(file);
            assertNull("The file is not cached while the transaction lasts", cache2.get(FILE_ID));
         }
         finally
         {
            transactions.commit();
         }
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache2);
         server2.getItemData(FILE_ID);
         assertNotNull("The file is cached again after the transaction", cache2.get(FILE_ID));
      });
   }

   private interface StorageRead
   {
      void read(CacheableWorkspaceDataManager server) throws Exception;
   }

   /**
    * A transaction ends during its first read, or during a later one that gives the state of the first: what the read
    * gives is not served, and the file is cached again afterwards.
    */
   public void testTransactionThatEndsDuringARead() throws Exception
   {
      for (boolean firstRead : new boolean[]{true, false})
      {
         inTwoServers(REPLICATED, (storage, server1, server2) -> {
            String message = firstRead ? "The first read" : "A later read";
            WorkspaceStorageCache cache2 = server2.getCache();
            NodeData folder = (NodeData)server2.getItemData(FOLDER_ID);
            AccessControlList[] folderAcl = new AccessControlList[1];
            TransactionManager transactions = ((ISPNCacheWorkspaceStorageCache)cache2).getTransactionManager();
            transactions.begin();
            try
            {
               if (!firstRead)
               {
                  server2.getItemData(FILE_ID);
                  inAnotherThread(() -> folderAcl[0] = changeFolder(storage, server1));
                  // the transaction still gives the folder as before the change
                  storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], null);
               }
               storage.duringNextRead = () -> {
                  if (firstRead)
                  {
                     inAnotherThread(() -> folderAcl[0] = changeFolder(storage, server1));
                  }
                  else
                  {
                     storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, PRIVILEGEABLE, new AccessControlList(null, folderAcl[0]
                        .getPermissionEntries()));
                  }
                  transactions.rollback();
                  TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache2);
               };
               server2.getChildNodesData(folder);
            }
            finally
            {
               if (transactions.getStatus() != Status.STATUS_NO_TRANSACTION)
               {
                  transactions.rollback();
               }
            }

            assertNull(message + " is over", storage.duringNextRead);
            assertEquals(message, folderAcl[0].dump(), fileACL(server2));
            TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache2);
            assertEquals(message + ", after the pass", folderAcl[0].dump(), fileACL(server2));
            assertNotNull(message + ", the file is cached again", cache2.get(FILE_ID));
         });
      }
   }

   /**
    * Saves add files below a changed folder, on one server then on the other, each one begun before the former one is
    * committed, and the first one before the change. The first one sends the change again, the others do not: the pass
    * that follows each of them, except the first one, lets the file be cached on both servers.
    */
   public void testFolderChangedBeforeSavesThatOverlap() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         CacheableWorkspaceDataManager[] servers = {server1, server2};
         StorageAccess save = server1.getCache().startStorageAccess();
         AccessControlList folderAcl = changeFolder(storage, server1);
         for (int i = 0; i < 20; i++)
         {
            StorageAccess next = servers[(i + 1) % 2].getCache().startStorageAccess();
            String id = "acl-added" + i;
            QPath path = QPath.makeChildPath(FOLDER_PATH, new QName("", id), 1, id);
            storage.put(id, path, FOLDER_ID, new InternalQName[0], null);
            PlainChangesLog log = new PlainChangesLogImpl();
            log.add(ItemState.createAddedState(node(id, path, FOLDER_ID, new InternalQName[0], folderAcl)));
            ItemStateChangesLog changes = new TransactionChangesLog(log);
            servers[i % 2].getCache().onSaveItems(changes);
            save.committed(changes);
            save.end();
            save = next;

            for (CacheableWorkspaceDataManager server : servers)
            {
               TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
               String message = "After save " + i + " on server " + (server == server1 ? 1 : 2);
               assertEquals(message, folderAcl.dump(), fileACL(server));
               assertTrue(message + ", the file is cached", i == 0 || server.getCache().get(FILE_ID) != null);
            }
         }
         save.end();
      });
   }

   /**
    * A folder no cache holds gets its first permission entries: the ACL of a file read by its identifier, on the server
    * that saves and on the other one, has these entries.
    */
   public void testFirstEntriesOfAFolderNoCacheHolds() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         server1.getCache().remove(TOP_ID, server1.getCache().get(TOP_ID));
         AccessControlList folderAcl = changeFolder(storage, server1);
         for (CacheableWorkspaceDataManager server : new CacheableWorkspaceDataManager[]{server1, server2})
         {
            TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
            assertNull("The folder is not cached", server.getCache().get(FOLDER_ID));
            assertEquals("ACL of the file", folderAcl.dump(), fileACL(server));
         }
      });
   }

   /**
    * The other server gives the file until the save of its folder is committed, learns that the folder has permission
    * entries of its own, and only then reads the file again. Each server removes the file from its own memory.
    */
   public void testOrderOfTheStepsOfASave() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         server1.getItemData(FILE_ID);
         server2.getItemData(FILE_ID);
         List<String> calls = new CopyOnWriteArrayList<String>();
         storage.duringCommit = () -> calls.add("commit, file served " + (server1.getCache().get(FILE_ID) != null)
            + " " + (server2.getCache().get(FILE_ID) != null));
         server2.getCache().addListener(new WorkspaceStorageCacheListener()
         {
            public void onCacheEntryAdded(ItemData data)
            {
               // Only the saves of access lists are listened to
            }

            public void onCacheEntryUpdated(ItemData data)
            {
               // Only the saves of access lists are listened to
            }

            @Override
            public void onOwnACLsSaved(Collection<String> ownerIds, Collection<String> permissionsIds)
            {
               calls.add(ownerIds + " " + permissionsIds + ", file served " + (server2.getCache().get(FILE_ID) != null));
            }
         });
         changeFolder(storage, server1);

         assertEquals(Arrays.asList("commit, file served true true", "[] [" + FOLDER_ID + "], file served true"),
            calls);
         assertNull("The file is read again after the save", server2.getCache().get(FILE_ID));
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server1.getCache());
         assertFalse("The file is removed", TesterISPNCacheWorkspaceStorageCache.hasInMemory(server1.getCache(),
            FILE_ID));
         assertTrue("The other server removes it itself", TesterISPNCacheWorkspaceStorageCache.hasInMemory(server2
            .getCache(), FILE_ID));
      });
   }

   /**
    * A folder with its own permission entries is added below a folder just changed, and is not cached: the ACL of a file
    * below it, read by its identifier, has its entries on both servers.
    */
   public void testFolderAddedBelowAChangedOne() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         changeFolder(storage, server1);
         AccessControlList addedAcl = new AccessControlList("topOwner", aclEntries("addedEntry"));
         QPath addedPath = QPath.makeChildPath(FOLDER_PATH, new QName("", "acl-added"), 1, "acl-added");
         QPath addedFilePath = QPath.makeChildPath(addedPath, new QName("", "acl-addedFile"), 1, "acl-addedFile");
         storage.put("acl-added", addedPath, FOLDER_ID, PRIVILEGEABLE, new AccessControlList(null,
            addedAcl.getPermissionEntries()));
         storage.put("acl-addedFile", addedFilePath, "acl-added", new InternalQName[0], null);
         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(ItemState.createAddedState(node("acl-added", addedPath, FOLDER_ID, PRIVILEGEABLE, addedAcl)));
         log.add(ItemState.createAddedState(node("acl-addedFile", addedFilePath, "acl-added", new InternalQName[0],
            addedAcl)));
         server1.save(new TransactionChangesLog(log));

         for (CacheableWorkspaceDataManager server : new CacheableWorkspaceDataManager[]{server1, server2})
         {
            assertNull("The added folder is not cached", server.getCache().get("acl-added"));
            assertEquals("ACL of the added file", addedAcl.dump(), ((NodeData)server.getItemData("acl-addedFile"))
               .getACL().dump());
         }
      });
   }

   /**
    * A file loses its own permission entries on a server while another one changes its folder.
    */
   public void testFileLosesItsEntriesWhileItsFolderChanges() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         storage.put(FILE_ID, FILE_PATH, FOLDER_ID, PRIVILEGEABLE, new AccessControlList(null, aclEntries("fileEntry")));
         assertEquals("fileEntry", ((NodeData)server1.getItemData(FILE_ID)).getACL().getPermissionEntries().get(0)
            .getIdentity());
         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(ItemState.createDeletedState(permissions(FILE_ID, FILE_PATH)));
         log.add(new ItemState(node(FILE_ID, FILE_PATH, FOLDER_ID, new InternalQName[0], TOP_ACL),
            ItemState.MIXIN_CHANGED, false, null));
         assertACLOfAFileSavedWhileItsFolderChanges(log, storage, server1, server2);
      });
   }

   /**
    * A file is added on a server while another one changes its folder.
    */
   public void testFileAddedWhileItsFolderChanges() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         server1.getItemData(FOLDER_ID);
         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(ItemState.createAddedState(node(FILE_ID, FILE_PATH, FOLDER_ID, new InternalQName[0], TOP_ACL)));
         assertACLOfAFileSavedWhileItsFolderChanges(log, storage, server1, server2);
      });
   }

   /**
    * Saves the changes of the file on the first server, the second one changing the folder and doing its pass between
    * the time the first one computes the ACL of the file and its commit.
    */
   private void assertACLOfAFileSavedWhileItsFolderChanges(PlainChangesLog log, NodeStorage storage,
      CacheableWorkspaceDataManager server1, CacheableWorkspaceDataManager server2) throws Exception
   {
      AccessControlList[] folderAcl = new AccessControlList[1];
      server1.addItemPersistenceListener(new MandatoryItemsPersistenceListener()
      {
         public boolean isTXAware()
         {
            return true;
         }

         public void onSaveItems(ItemStateChangesLog itemStates)
         {
            inAnotherThread(() -> {
               storage.put(FILE_ID, FILE_PATH, FOLDER_ID, new InternalQName[0], null);
               folderAcl[0] = changeFolder(storage, server2);
               TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server2.getCache());
            });
         }
      });
      server1.save(new TransactionChangesLog(log));

      assertNotNull("The folder is changed during the save", folderAcl[0]);
      for (CacheableWorkspaceDataManager server : new CacheableWorkspaceDataManager[]{server1, server2})
      {
         String message = "ACL of the file on server " + (server == server1 ? 1 : 2);
         assertEquals(message, folderAcl[0].dump(), fileACL(server));
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
         assertEquals(message + " after the pass", folderAcl[0].dump(), fileACL(server));
      }
   }

   /**
    * A folder is moved, with a move that does not list the items below, in the same save as a change of its permission
    * entries or of the ones of a node below it, before or after this change: a file below them has the ACL of the
    * storage on each server, whether the path it is cached with has the identifiers of the nodes above it or not.
    */
   public void testNodeChangedInTheSaveThatMovesItsFolder() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         for (String changedId : new String[]{FOLDER_ID, FILE_ID})
         {
            for (boolean moveFirst : new boolean[]{false, true})
            {
               for (boolean identified : new boolean[]{true, false})
               {
                  String message = changedId + " changed " + (moveFirst ? "after" : "before") + " the move, path with"
                     + (identified ? "" : "out") + " identifiers";
                  CacheableWorkspaceDataManager[] both = {server1, server2};
                  for (CacheableWorkspaceDataManager[] holders : new CacheableWorkspaceDataManager[][]{both, {server2}})
                  {
                     AccessControlList acl = cacheSubFile(storage, both, identified, holders);
                     putMovedTree(storage, changedId, acl);
                     PlainChangesLog log = new PlainChangesLogImpl();
                     if (moveFirst)
                     {
                        addMove(log);
                     }
                     addChange(log, changedId, moveFirst ? MOVED_PATH : FOLDER_PATH, acl);
                     if (!moveFirst)
                     {
                        addMove(log);
                     }
                     server1.save(new TransactionChangesLog(log));
                     assertACL(message + (holders == both ? "" : ", cached on the other server only"), acl, both,
                        SUB_FILE_ID);
                  }
               }
            }
         }
      });
   }

   /**
    * A folder or a node below it, changed by a server while the other one saves the move.
    */
   public void testNodeChangedWhileItsFolderIsMoved() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         Action[] duringSave = new Action[1];
         server1.addItemPersistenceListener(new MandatoryItemsPersistenceListener()
         {
            public boolean isTXAware()
            {
               return true;
            }

            public void onSaveItems(ItemStateChangesLog itemStates)
            {
               inAnotherThread(duringSave[0]);
            }
         });
         CacheableWorkspaceDataManager[] both = {server1, server2};
         for (String changedId : new String[]{FOLDER_ID, FILE_ID})
         {
            for (boolean listed : new boolean[]{false, true})
            {
               for (boolean identified : new boolean[]{true, false})
               {
                  AccessControlList acl = cacheSubFile(storage, both, identified, both);
                  duringSave[0] = () -> {
                     PlainChangesLog change = new PlainChangesLogImpl();
                     addChange(change, changedId, FOLDER_PATH, acl);
                     server2.save(new TransactionChangesLog(change));
                     putMovedTree(storage, changedId, acl);
                  };
                  PlainChangesLog move = new PlainChangesLogImpl();
                  addMove(move);
                  if (listed)
                  {
                     QPath filePath = QPath.makeChildPath(MOVED_PATH, new QName("", FILE_ID), 1);
                     QPath subPath = QPath.makeChildPath(filePath, new QName("", SUB_FILE_ID), 1);
                     move.add(new ItemState(node(FILE_ID, filePath, FOLDER_ID, new InternalQName[0], TOP_ACL),
                        ItemState.RENAMED, false, null, false, false));
                     move.add(new ItemState(node(SUB_FILE_ID, subPath, FILE_ID, new InternalQName[0], TOP_ACL),
                        ItemState.RENAMED, false, null, false, false));
                     move.getAllStates().removeIf(ItemState::isPathChanged);
                  }
                  server1.save(new TransactionChangesLog(move));
                  assertACL(changedId + " changed during the move" + (listed ? " with its descendants" : "")
                     + ", path with" + (identified ? "" : "out") + " identifiers", acl, both, SUB_FILE_ID);
               }
            }
         }
      });
   }

   /**
    * Has the given servers hold a file below the file, which gets its whole ACL from the top node.
    *
    * @param identified whether the path of the file has the identifiers of the nodes above it
    * @return the ACL to give to a node above the file
    */
   private static AccessControlList cacheSubFile(NodeStorage storage, CacheableWorkspaceDataManager[] servers,
      boolean identified, CacheableWorkspaceDataManager... holders) throws Exception
   {
      InternalQName[] none = new InternalQName[0];
      storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, none, null);
      storage.put(FILE_ID, FILE_PATH, FOLDER_ID, none, null);
      storage.put(SUB_FILE_ID, identified ? subFilePath(FOLDER_PATH) : QPath.makeChildPath(QPath.makeChildPath(
         QPath.makeChildPath(TOP_PATH, new QName("", FOLDER_ID), 1), new QName("", FILE_ID), 1), new QName("",
            SUB_FILE_ID), 1), FILE_ID, none, null);
      for (CacheableWorkspaceDataManager server : servers)
      {
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
         ((ISPNCacheWorkspaceStorageCache)server.getCache()).clean();
      }
      for (CacheableWorkspaceDataManager holder : holders)
      {
         assertEquals("ACL before the save", TOP_ACL.dump(), ((NodeData)holder.getItemData(SUB_FILE_ID)).getACL()
            .dump());
         assertTrue("The file is cached", TesterISPNCacheWorkspaceStorageCache.hasInMemory(holder.getCache(),
            SUB_FILE_ID));
      }
      return new AccessControlList("topOwner", aclEntries("folderEntry" + storage.folderChanges.incrementAndGet()));
   }

   /**
    * Checks the ACL of nodes, read by their identifier on each server before the pass in the background and after it.
    */
   private static void assertACL(String message, AccessControlList acl, CacheableWorkspaceDataManager[] servers,
      String... ids) throws Exception
   {
      for (CacheableWorkspaceDataManager server : servers)
      {
         String onServer = message + ", server " + (server == servers[0] ? 1 : 2) + ", ";
         for (String id : ids)
         {
            assertEquals(onServer + id, acl.dump(), ((NodeData)server.getItemData(id)).getACL().dump());
         }
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server.getCache());
         for (String id : ids)
         {
            assertEquals(onServer + id + " after the pass", acl.dump(), ((NodeData)server.getItemData(id)).getACL()
               .dump());
         }
      }
   }

   private static QPath childPath(QPath parentPath, String id)
   {
      return QPath.makeChildPath(parentPath, new QName("", id), 1, id);
   }

   private static void putMovedTree(NodeStorage storage, String changedId, AccessControlList acl)
   {
      InternalQName[] none = new InternalQName[0];
      QPath folderPath = QPath.makeChildPath(TOP_PATH, new QName("", "acl-moved"), 1, FOLDER_ID);
      AccessControlList own = new AccessControlList(null, acl.getPermissionEntries());
      boolean folder = FOLDER_ID.equals(changedId);
      storage.put(FOLDER_ID, folderPath, TOP_ID, folder ? PRIVILEGEABLE : none, folder ? own : null);
      storage.put(FILE_ID, childPath(folderPath, FILE_ID), FOLDER_ID, folder ? none : PRIVILEGEABLE, folder ? null
         : own);
      storage.put(SUB_FILE_ID, subFilePath(folderPath), FILE_ID, none, null);
   }

   private static QPath subFilePath(QPath folderPath)
   {
      return childPath(childPath(folderPath, FILE_ID), SUB_FILE_ID);
   }

   private static void addChange(PlainChangesLog log, String id, QPath folderPath, AccessControlList acl)
   {
      boolean folder = FOLDER_ID.equals(id);
      QPath path = folder ? folderPath : QPath.makeChildPath(folderPath, new QName("", FILE_ID), 1);
      log.add(new ItemState(node(id, path, folder ? TOP_ID : FOLDER_ID, PRIVILEGEABLE, acl), ItemState.MIXIN_CHANGED,
         false, null));
      log.add(ItemState.createAddedState(permissions(id, path)));
   }

   /**
    * Adds the states of a move of the folder that does not list the items below.
    */
   private static void addMove(PlainChangesLog log)
   {
      NodeData former = node(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], TOP_ACL);
      for (ItemState state : log.getAllStates())
      {
         former = state.isMixinChanged() && FOLDER_ID.equals(state.getData().getIdentifier())
            ? (NodeData)state.getData() : former;
      }
      NodeData moved = node(FOLDER_ID, MOVED_PATH, TOP_ID, former.getMixinTypeNames(), former.getACL());
      log.add(new ItemState(former, ItemState.DELETED, true, null, false, true));
      log.add(new ItemState(moved, ItemState.PATH_CHANGED, false, null, false, false, FOLDER_PATH));
      log.add(new ItemState(moved, ItemState.RENAMED, true, null, false, true));
   }

   /**
    * A read in a transaction which ends meanwhile gives its result and ends: the files are cached again after a later
    * change.
    */
   public void testReadInATransactionThatEndsMeanwhile() throws Exception
   {
      assertReadEndsWithItsTransaction(synchronization -> {
         throw new IllegalStateException("The transaction is not active");
      });
      assertReadEndsWithItsTransaction(synchronization -> synchronization.afterCompletion(Status.STATUS_ROLLEDBACK));
   }

   private void assertReadEndsWithItsTransaction(Consumer<Synchronization> registration) throws Exception
   {
      inTwoServers(REPLICATED, (storage, server1, server2) -> {
         TransactionManager transactions = ((ISPNCacheWorkspaceStorageCache)server2.getCache()).getTransactionManager();
         Transaction ending = (Transaction)Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{Transaction.class}, (proxy, method, args) -> {
               switch (method.getName())
               {
                  case "getStatus" :
                     return Status.STATUS_ACTIVE;
                  case "registerSynchronization" :
                     registration.accept((Synchronization)args[0]);
                     return null;
                  case "hashCode" :
                     return System.identityHashCode(proxy);
                  case "equals" :
                     return proxy == args[0];
                  default :
                     return null;
               }
            });
         Field field = WorkspacePersistentDataManager.class.getDeclaredField("transactionManager");
         field.setAccessible(true);
         field.set(server2, Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TransactionManager.class},
            (proxy, method, args) -> "getTransaction".equals(method.getName()) ? ending : method.invoke(transactions,
               args)));
         try
         {
            assertEquals("ACL of the file", TOP_ACL.dump(), fileACL(server2));
         }
         finally
         {
            field.set(server2, transactions);
         }
         Field transactionsField = CacheableWorkspaceDataManager.class.getDeclaredField("readingTransactions");
         transactionsField.setAccessible(true);
         assertEquals("Transactions in progress", Collections.emptyMap(), transactionsField.get(server2));
         AccessControlList folderAcl = changeFolder(storage, server1);
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(server2.getCache());

         assertEquals("ACL of the file", folderAcl.dump(), fileACL(server2));
         assertNotNull("The file is cached again", server2.getCache().get(FILE_ID));
      });
   }

   /**
    * A save the storage refuses leaves the files of the caches.
    */
   public void testFilesStayCachedAfterASaveThatFails() throws Exception
   {
      inEachMode((storage, server1, server2) -> {
         server1.getItemData(FILE_ID);
         server2.getItemData(FILE_ID);
         storage.refuseSaves = true;
         try
         {
            changeFolder(storage, server1);
            fail("The save must fail");
         }
         catch (RepositoryException e)
         {
            assertNotNull("The file is cached on the server that saves", server1.getCache().get(FILE_ID));
            assertNotNull("The file is cached on the other server", server2.getCache().get(FILE_ID));
         }
      });
   }

   /**
    * A save of a user transaction that another thread rolls back, as after a timeout, ends with the transaction: the
    * files are cached again after a later change.
    */
   public void testSaveOfATransactionRolledBackByAnotherThread() throws Exception
   {
      inTwoServers(REPLICATED, (storage, server1, server2) -> {
         WorkspaceStorageCache cache = server1.getCache();
         CacheableWorkspaceDataManager inUserTransaction =
            new CacheableWorkspaceDataManager((WorkspaceEntry)repository.getWorkspaceContainer("ws").getComponent(
               WorkspaceEntry.class), storage, cache, new SystemDataContainerHolder(storage),
               new TransactionWithoutCallbacks(container.getContext()));
         TransactionManager transactions = ((ISPNCacheWorkspaceStorageCache)cache).getTransactionManager();
         transactions.begin();
         try
         {
            changeFolder(storage, inUserTransaction);
         }
         finally
         {
            transactions.rollback();
         }
         AccessControlList folderAcl = changeFolder(storage, server2);
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);

         assertEquals("ACL of the file", folderAcl.dump(), fileACL(server1));
         assertNotNull("The file is cached again", cache.get(FILE_ID));
      });
   }

   /**
    * The user transaction of a save. Its listeners belong to its thread: they are not called when another one ends it.
    */
   private static class TransactionWithoutCallbacks extends TransactionableResourceManager
   {
      TransactionWithoutCallbacks(ExoContainerContext context)
      {
         super(context);
      }

      @Override
      public boolean isGlobalTxActive()
      {
         return true;
      }

      @Override
      public void addListener(TransactionableResourceManagerListener listener)
      {
         // This transaction calls no listener
      }

      @Override
      public void putSharedObject(String key, Object value)
      {
         // This transaction shares no object
      }

      @Override
      public <T> T getSharedObject(String key)
      {
         return null;
      }
   }

   private static final InternalQName[] PRIVILEGEABLE = {Constants.EXO_PRIVILEGEABLE};

   private static final String TOP_ID = "acl-top";

   private static final String FOLDER_ID = "acl-folder";

   private static final String FILE_ID = "acl-file";

   private static final String SUB_FILE_ID = "acl-subFile";

   private static final QPath TOP_PATH = new QPath(new QPathEntry[]{new QPathEntry("", TOP_ID, 1, TOP_ID)});

   private static final QPath FOLDER_PATH = QPath.makeChildPath(TOP_PATH, new QName("", FOLDER_ID), 1, FOLDER_ID);

   private static final QPath FILE_PATH = QPath.makeChildPath(FOLDER_PATH, new QName("", FILE_ID), 1, FILE_ID);

   /**
    * The path a move gives to the folder, without its identifier
    */
   private static final QPath MOVED_PATH = QPath.makeChildPath(TOP_PATH, new QName("", "acl-moved"), 1);

   private static final AccessControlList TOP_ACL = new AccessControlList("topOwner", aclEntries("topEntry"));

   private interface FileRead
   {
      NodeData read(CacheableWorkspaceDataManager server) throws Exception;
   }

   /**
    * The ways to read the file, each one from its folder but by its identifier.
    */
   private static final Map<String, FileRead> READS = new LinkedHashMap<String, FileRead>();

   static
   {
      READS.put("by identifier", server -> (NodeData)server.getItemData(FILE_ID));
      READS.put("by name", server -> (NodeData)server.getItemData((NodeData)server.getItemData(FOLDER_ID),
         new QPathEntry("", FILE_ID, 1), ItemType.NODE));
      READS.put("with the children", server -> server.getChildNodesData((NodeData)server.getItemData(FOLDER_ID)).get(0));
      READS.put("with a page of children", server -> {
         List<NodeData> page = new ArrayList<NodeData>();
         server.getChildNodesDataByPage((NodeData)server.getItemData(FOLDER_ID), 0, 0, 10, page);
         return page.get(0);
      });
      READS.put("by pattern", server -> server.getChildNodesData((NodeData)server.getItemData(FOLDER_ID),
         Collections.<QPathEntryFilter> singletonList(new PatternQPathEntryFilter(new PatternQPathEntry("",
            "acl-f*", -1)))).get(0));
   }

   private static String fileACL(CacheableWorkspaceDataManager server) throws Exception
   {
      return READS.get("by identifier").read(server).getACL().dump();
   }

   /**
    * Gives the folder an only permission entry of its own, another one each time, in the storage and with a save of a
    * server.
    *
    * @return the ACL of the folder
    */
   private static AccessControlList changeFolder(NodeStorage storage, CacheableWorkspaceDataManager server)
      throws RepositoryException
   {
      AccessControlList acl =
         new AccessControlList("topOwner", aclEntries("folderEntry" + storage.folderChanges.incrementAndGet()));
      storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, PRIVILEGEABLE, new AccessControlList(null,
         acl.getPermissionEntries()));
      PlainChangesLog log = new PlainChangesLogImpl();
      log.add(new ItemState(node(FOLDER_ID, FOLDER_PATH, TOP_ID, PRIVILEGEABLE, acl), ItemState.MIXIN_CHANGED, false,
         null));
      log.add(ItemState.createAddedState(permissions(FOLDER_ID, FOLDER_PATH)));
      server.save(new TransactionChangesLog(log));
      return acl;
   }

   private static PropertyData permissions(String nodeId, QPath nodePath)
   {
      return new PersistedPropertyData(nodeId + "-permissions", QPath.makeChildPath(nodePath,
         Constants.EXO_PERMISSIONS), nodeId, 1, PropertyType.STRING, true, new ArrayList<ValueData>(),
         new SimplePersistedSize(0));
   }

   private interface Action
   {
      void run() throws Exception;
   }

   /**
    * Runs an action out of the transaction of the current thread.
    */
   private static void inAnotherThread(Action action)
   {
      try
      {
         CompletableFuture.runAsync(() -> {
            try
            {
               action.run();
            }
            catch (Exception e)
            {
               throw new IllegalStateException(e);
            }
         }).get(60, TimeUnit.SECONDS);
      }
      catch (Exception e)
      {
         throw new IllegalStateException(e);
      }
   }

   private interface TwoServers
   {
      void run(NodeStorage storage, CacheableWorkspaceDataManager server1, CacheableWorkspaceDataManager server2)
         throws Exception;
   }

   private void inEachMode(TwoServers scenario) throws Exception
   {
      inTwoServers(REPLICATED, scenario);
      inTwoServers(INVALIDATED, scenario);
   }

   /**
    * Runs a scenario with the data managers of two servers whose caches form a cluster, over a storage which holds a top
    * node with its own ACL, a folder below it and a file below the folder. The first cache holds the top node.
    */
   private void inTwoServers(String configuration, TwoServers scenario) throws Exception
   {
      NodeStorage storage = new NodeStorage();
      InternalQName[] both = {Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE};
      storage.put(TOP_ID, TOP_PATH, null, both, TOP_ACL);
      storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], null);
      storage.put(FILE_ID, FILE_PATH, FOLDER_ID, new InternalQName[0], null);

      List<CacheableWorkspaceDataManager> servers = new ArrayList<CacheableWorkspaceDataManager>();
      try
      {
         for (int i = 0; i < 2; i++)
         {
            WorkspaceEntry entry =
               (WorkspaceEntry)repository.getWorkspaceContainer("ws").getComponent(WorkspaceEntry.class);
            CacheableWorkspaceDataManager server =
               new CacheableWorkspaceDataManager(entry, storage, getCacheImpl(configuration),
                  new SystemDataContainerHolder(storage));
            servers.add(server);
            server.start();
            assertTrue("The filters are loaded", server.reloadFilters());
         }
         servers.get(0).getCache().put(node(TOP_ID, TOP_PATH, null, both, TOP_ACL));

         scenario.run(storage, servers.get(0), servers.get(1));
      }
      finally
      {
         for (CacheableWorkspaceDataManager server : servers)
         {
            server.stop();
            finalize((ISPNCacheWorkspaceStorageCache)server.getCache());
         }
      }
   }

   private static NodeData node(String id, QPath path, String parentId, InternalQName[] mixins, AccessControlList acl)
   {
      return new PersistedNodeData(id, path, parentId, 1, 0, Constants.NT_UNSTRUCTURED, mixins, acl);
   }

   private static List<AccessControlEntry> aclEntries(String identity)
   {
      return Arrays.asList(new AccessControlEntry(identity, PermissionType.READ));
   }

   /**
    * A storage giving its nodes by identifier, with the part of the ACL each one has of its own, or from their parent,
    * with their whole ACL, which keeps the identifiers read. The tests put the nodes a save changes themselves.
    */
   private class NodeStorage extends TestWorkspaceDataContainer
   {
      private final Map<String, NodeData> nodes = new ConcurrentHashMap<String, NodeData>();

      private final List<String> reads = new CopyOnWriteArrayList<String>();

      /**
       * What happens once the next read has its result, before it gives it
       */
      private volatile Action duringNextRead;

      private volatile Action duringCommit;

      private volatile boolean refuseSaves;

      private final AtomicInteger folderChanges = new AtomicInteger();

      private <T> T read(String what, T result) throws RepositoryException
      {
         reads.add(what);
         Action action = duringNextRead;
         duringNextRead = null;
         if (action != null)
         {
            try
            {
               action.run();
            }
            catch (Exception e)
            {
               throw new RepositoryException(e);
            }
         }
         return result;
      }

      private List<NodeData> children(NodeData parent)
      {
         List<NodeData> children = new ArrayList<NodeData>();
         for (NodeData child : nodes.values())
         {
            if (parent.getIdentifier().equals(child.getParentIdentifier()))
            {
               AccessControlList own = child.getACL() == null ? new AccessControlList(null, null) : child.getACL();
               children.add(node(child.getIdentifier(), child.getQPath(), child.getParentIdentifier(),
                  child.getMixinTypeNames(), new AccessControlList(own.hasOwner() ? own.getOwner() : parent.getACL()
                     .getOwner(), own.hasPermissions() ? own.getPermissionEntries() : parent.getACL()
                     .getPermissionEntries())));
            }
         }
         return children;
      }

      void put(String id, QPath path, String parentId, InternalQName[] mixins, AccessControlList acl)
      {
         nodes.put(id, node(id, path, parentId, mixins, acl));
      }

      @Override
      public WorkspaceStorageConnection openConnection()
      {
         return new TestWorkspaceStorageConnection()
         {
            @Override
            public ItemData getItemData(String identifier) throws RepositoryException
            {
               return read(identifier, nodes.get(identifier));
            }

            @Override
            public ItemData getItemData(NodeData parent, QPathEntry name, ItemType itemType) throws RepositoryException
            {
               for (NodeData child : children(parent))
               {
                  if (child.getQPath().getName().getName().equals(name.getName()))
                  {
                     return read("child of " + parent.getIdentifier(), child);
                  }
               }
               return null;
            }

            @Override
            public List<NodeData> getChildNodesData(NodeData parent) throws RepositoryException
            {
               return read("children of " + parent.getIdentifier(), children(parent));
            }

            @Override
            public List<NodeData> getChildNodesData(NodeData parent, List<QPathEntryFilter> patterns)
               throws RepositoryException
            {
               return getChildNodesData(parent);
            }

            @Override
            public int getLastOrderNumber(NodeData parent) throws RepositoryException
            {
               return read("last order number of " + parent.getIdentifier(), children(parent).size() - 1);
            }

            @Override
            public boolean getChildNodesDataByPage(NodeData parent, int fromOrderNum, int offset, int pageSize,
               List<NodeData> childs) throws RepositoryException
            {
               childs.addAll(getChildNodesData(parent));
               return false;
            }

            @Override
            public void add(NodeData data)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void add(PropertyData data, ChangedSizeHandler sizeHandler)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void update(NodeData data)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void delete(NodeData data)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void rename(NodeData data)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void delete(PropertyData data, ChangedSizeHandler sizeHandler)
            {
               // The test changes the stored nodes itself
            }

            @Override
            public void prepare()
            {
               if (refuseSaves)
               {
                  throw new IllegalStateException("The storage refuses the save");
               }
            }

            @Override
            public void commit()
            {
               if (duringCommit != null)
               {
                  inAnotherThread(duringCommit);
               }
            }

            @Override
            public void rollback()
            {
               // Nothing was written
            }

            @Override
            public boolean isOpened()
            {
               return true;
            }

            @Override
            public List<ACLHolder> getACLHolders()
            {
               List<ACLHolder> holders = new ArrayList<ACLHolder>();
               for (NodeData node : nodes.values())
               {
                  if (node.getACL() != null)
                  {
                     ACLHolder holder = new ACLHolder(node.getIdentifier());
                     holder.setOwner(node.getACL().hasOwner());
                     holder.setPermissions(node.getACL().hasPermissions());
                     holders.add(holder);
                  }
               }
               return holders;
            }
         };
      }

      @Override
      public WorkspaceStorageConnection openConnection(boolean readOnly)
      {
         return openConnection();
      }
   }

   /**
    * Stops the cache and its manager, which the factory stops with the last cache it knows for it: a manager left running
    * stays a member of the cluster of the next tests.
    */
   @Override
   @SuppressWarnings({"rawtypes", "unchecked"})
   protected void finalize(ISPNCacheWorkspaceStorageCache cache)
   {
      try
      {
         Map map = cacheManagersOfTheFactory();
         Map backupMap = new HashMap(map);
         map.clear();
         map.putAll(cacheManagers.remove(cache));
         try
         {
            TesterISPNCacheWorkspaceStorageCache.stop(cache);
         }
         finally
         {
            map.clear();
            map.putAll(backupMap);
         }
      }
      catch (ReflectiveOperationException e)
      {
         throw new IllegalStateException(e);
      }
   }   
}