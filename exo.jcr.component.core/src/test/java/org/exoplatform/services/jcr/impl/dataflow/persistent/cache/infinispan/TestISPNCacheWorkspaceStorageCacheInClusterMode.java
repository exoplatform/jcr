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

import org.exoplatform.commons.utils.QName;
import org.exoplatform.container.configuration.ConfigurationManagerImpl;
import org.exoplatform.services.jcr.access.AccessControlEntry;
import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.config.CacheEntry;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.dataflow.ItemState;
import org.exoplatform.services.jcr.dataflow.PlainChangesLog;
import org.exoplatform.services.jcr.dataflow.PlainChangesLogImpl;
import org.exoplatform.services.jcr.dataflow.TransactionChangesLog;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedNodeData;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedPropertyData;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache;
import org.exoplatform.services.jcr.datamodel.InternalQName;
import org.exoplatform.services.jcr.datamodel.ItemData;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.datamodel.ValueData;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.dataflow.persistent.ACLHolder;
import org.exoplatform.services.jcr.impl.dataflow.persistent.CacheableWorkspaceDataManager;
import org.exoplatform.services.jcr.impl.dataflow.persistent.SimplePersistedSize;
import org.exoplatform.services.jcr.impl.dataflow.persistent.TestWorkspaceStorageCacheInClusterMode;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.ISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.TesterISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.storage.SystemDataContainerHolder;
import org.exoplatform.services.jcr.infinispan.ISPNCacheFactory;
import org.exoplatform.services.jcr.storage.WorkspaceStorageConnection;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.jcr.PropertyType;

/**
 * @author <a href="mailto:nfilotto@exoplatform.com">Nicolas Filotto</a>
 * @version $Id$
 *
 */
public class TestISPNCacheWorkspaceStorageCacheInClusterMode extends TestWorkspaceStorageCacheInClusterMode<ISPNCacheWorkspaceStorageCache>
{

   @SuppressWarnings({"rawtypes", "unchecked"})
   public ISPNCacheWorkspaceStorageCache getCacheImpl() throws Exception
   {
      // Clear the Cache Factory to avoid getting several times the same cache
      Field singletonField = ISPNCacheFactory.class.getDeclaredField("CACHE_MANAGERS");
      singletonField.setAccessible(true);
      Map map = (Map)singletonField.get(null);
      Map backupMap = new HashMap(map);
      map.clear();
      ArrayList<SimpleParameterEntry> list = new ArrayList<SimpleParameterEntry>();
      list.add(new SimpleParameterEntry(ISPNCacheFactory.INFINISPAN_CONFIG,
         "jar:/conf/standalone/cluster/test-infinispan-config.xml"));
      list.add(new SimpleParameterEntry("infinispan-cluster-name", "TestISPNCacheWorkspaceStorageCacheInClusterMode"));
      list.add(new SimpleParameterEntry("jgroups-configuration", "jar:/conf/standalone/cluster/flush-udp.xml"));
      
      CacheEntry entry = new CacheEntry(list);
      entry.setEnabled(true);
      WorkspaceEntry workspaceEntry = new WorkspaceEntry();
      workspaceEntry.setCache(entry);
      workspaceEntry.setUniqueName("MyWorkspace");
      try
      {
         return new ISPNCacheWorkspaceStorageCache(workspaceEntry, new ConfigurationManagerImpl());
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
      inTwoServers((storage, cache1, manager2, cache2) -> {
         InternalQName[] privilegeable = {Constants.EXO_PRIVILEGEABLE};
         storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, privilegeable, new AccessControlList(null,
            folderAcl.getPermissionEntries()));

         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(new ItemState(node(FOLDER_ID, FOLDER_PATH, TOP_ID, privilegeable, folderAcl),
            ItemState.MIXIN_CHANGED, false, null));
         log.add(ItemState.createAddedState(new PersistedPropertyData(FOLDER_ID + "-permissions", QPath.makeChildPath(
            FOLDER_PATH, Constants.EXO_PERMISSIONS), FOLDER_ID, 1, PropertyType.STRING, true,
            new ArrayList<ValueData>(), new SimplePersistedSize(0))));
         cache1.onSaveItems(new TransactionChangesLog(log));

         assertEquals("ACL of the file", folderAcl.dump(), ((NodeData)manager2.getItemData(FILE_ID)).getACL().dump());
      });
   }

   /**
    * A folder that inherits its whole ACL is replicated to another server: the ACL of a file below it, read there by its
    * identifier, is computed without reading the folder.
    */
   public void testACLBelowAFolderReplicatedWithoutItsOwnEntries() throws Exception
   {
      inTwoServers((storage, cache1, manager2, cache2) -> {
         NodeData folder = node(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], TOP_ACL);
         PlainChangesLog log = new PlainChangesLogImpl();
         log.add(ItemState.createAddedState(folder));
         cache1.onSaveItems(new TransactionChangesLog(log));
         assertNotNull("The folder is replicated", cache2.get(FOLDER_ID));
         cache2.remove(FOLDER_ID, folder);

         assertEquals("ACL of the file", TOP_ACL.dump(), ((NodeData)manager2.getItemData(FILE_ID)).getACL().dump());
         assertEquals("Nodes read from the storage", Arrays.asList(FILE_ID, TOP_ID), storage.reads);
      });
   }

   private static final String TOP_ID = "acl-top";

   private static final String FOLDER_ID = "acl-folder";

   private static final String FILE_ID = "acl-file";

   private static final QPath TOP_PATH = new QPath(new QPathEntry[]{new QPathEntry("", TOP_ID, 1, TOP_ID)});

   private static final QPath FOLDER_PATH = QPath.makeChildPath(TOP_PATH, new QName("", FOLDER_ID), 1, FOLDER_ID);

   private static final QPath FILE_PATH = QPath.makeChildPath(FOLDER_PATH, new QName("", FILE_ID), 1, FILE_ID);

   private static final AccessControlList TOP_ACL = new AccessControlList("topOwner", aclEntries("topEntry"));

   private interface TwoServers
   {
      void run(NodeStorage storage, WorkspaceStorageCache cache1, CacheableWorkspaceDataManager manager2,
         WorkspaceStorageCache cache2) throws Exception;
   }

   /**
    * Runs a scenario with the replicated caches of two servers and the data manager of the second one, over a storage
    * which holds a top node with its own ACL, a folder below it and a file below the folder. The first cache holds the
    * top node.
    */
   private void inTwoServers(TwoServers scenario) throws Exception
   {
      NodeStorage storage = new NodeStorage();
      InternalQName[] both = {Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE};
      storage.put(TOP_ID, TOP_PATH, null, both, TOP_ACL);
      storage.put(FOLDER_ID, FOLDER_PATH, TOP_ID, new InternalQName[0], null);
      storage.put(FILE_ID, FILE_PATH, FOLDER_ID, new InternalQName[0], null);

      ISPNCacheWorkspaceStorageCache cache1 = null;
      ISPNCacheWorkspaceStorageCache cache2 = null;
      CacheableWorkspaceDataManager manager2 = null;
      try
      {
         cache1 = getCacheImpl();
         cache2 = getCacheImpl();
         WorkspaceEntry entry =
            (WorkspaceEntry)repository.getWorkspaceContainer("ws").getComponent(WorkspaceEntry.class);
         manager2 =
            new CacheableWorkspaceDataManager(entry, storage, cache2, new SystemDataContainerHolder(storage));
         manager2.start();
         assertTrue("The filters are loaded", manager2.reloadFilters());
         cache1.put(node(TOP_ID, TOP_PATH, null, both, TOP_ACL));

         scenario.run(storage, cache1, manager2, cache2);
      }
      finally
      {
         if (manager2 != null)
         {
            manager2.stop();
         }
         if (cache1 != null)
         {
            finalize(cache1);
         }
         if (cache2 != null)
         {
            finalize(cache2);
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
    * A storage giving its nodes by identifier, with the part of the ACL each one has of its own, which keeps the
    * identifiers read.
    */
   private class NodeStorage extends TestWorkspaceDataContainer
   {
      private final Map<String, NodeData> nodes = new ConcurrentHashMap<String, NodeData>();

      private final List<String> reads = new CopyOnWriteArrayList<String>();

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
            public ItemData getItemData(String identifier)
            {
               reads.add(identifier);
               return nodes.get(identifier);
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

   protected void finalize(ISPNCacheWorkspaceStorageCache cache)
   {
      TesterISPNCacheWorkspaceStorageCache.stop(cache);
   }   
}