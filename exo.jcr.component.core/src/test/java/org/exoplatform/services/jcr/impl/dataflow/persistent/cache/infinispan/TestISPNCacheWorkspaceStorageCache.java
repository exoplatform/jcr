/*
 * Copyright (C) 2003-2011 eXo Platform SAS.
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
package org.exoplatform.services.jcr.impl.dataflow.persistent.cache.infinispan;

import org.exoplatform.container.configuration.ConfigurationManagerImpl;
import org.exoplatform.services.jcr.access.AccessControlEntry;
import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.config.CacheEntry;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.core.WorkspaceContainerFacade;
import org.exoplatform.services.jcr.dataflow.ItemState;
import org.exoplatform.services.jcr.dataflow.PlainChangesLog;
import org.exoplatform.services.jcr.dataflow.PlainChangesLogImpl;
import org.exoplatform.services.jcr.dataflow.TransactionChangesLog;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedNodeData;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedPropertyData;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache;
import org.exoplatform.services.jcr.datamodel.InternalQName;
import org.exoplatform.services.jcr.datamodel.ItemData;
import org.exoplatform.services.jcr.datamodel.ItemType;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.PropertyData;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.datamodel.ValueData;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.core.itemfilters.QPathEntryFilter;
import org.exoplatform.services.jcr.impl.dataflow.persistent.ACLHolder;
import org.exoplatform.services.jcr.impl.dataflow.persistent.CacheableWorkspaceDataManager;
import org.exoplatform.services.jcr.impl.dataflow.persistent.ChangedSizeHandler;
import org.exoplatform.services.jcr.impl.dataflow.persistent.SimplePersistedSize;
import org.exoplatform.services.jcr.impl.dataflow.persistent.WorkspaceStorageCacheBaseCase;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.ISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.TesterISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.storage.SystemDataContainerHolder;
import org.exoplatform.services.jcr.impl.storage.WorkspaceDataContainerBase;
import org.exoplatform.services.jcr.infinispan.CacheKey;
import org.exoplatform.services.jcr.storage.WorkspaceDataContainer;
import org.exoplatform.services.jcr.storage.WorkspaceStorageConnection;
import org.exoplatform.services.jcr.util.IdGenerator;
import org.infinispan.CacheSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.jcr.InvalidItemStateException;
import javax.jcr.PropertyType;
import javax.jcr.RepositoryException;

/**
 * Created by The eXo Platform SAS.
 * 
 * <br>Date:
 *
 * @author <a href="karpenko.sergiy@gmail.com">Karpenko Sergiy</a> 
 * @version $Id: TestISPNCacheWorkspaceStorageCache.java 111 2008-11-11 11:11:11Z serg $
 */
public class TestISPNCacheWorkspaceStorageCache extends WorkspaceStorageCacheBaseCase
{
   @Override
   public WorkspaceStorageCache getCacheImpl() throws Exception
   {
      return new ISPNCacheWorkspaceStorageCache(workspaceEntry(), new ConfigurationManagerImpl());
   }

   private static WorkspaceEntry workspaceEntry()
   {
      ArrayList<SimpleParameterEntry> list = new ArrayList<SimpleParameterEntry>();
      list.add(new SimpleParameterEntry("infinispan-configuration", "jar:/conf/standalone/test-infinispan-config.xml"));

      CacheEntry entry = new CacheEntry(list);
      entry.setEnabled(true);
      WorkspaceEntry workspaceEntry = new WorkspaceEntry();
      workspaceEntry.setUniqueName("WS_UUID");
      workspaceEntry.setCache(entry);
      return workspaceEntry;
   }

   public void testRaceConditions() throws Exception
   {
      MyWorkspaceStorageConnection con = new MyWorkspaceStorageConnection();
      WorkspaceDataContainer wdc = new MyWorkspaceDataContainer(con);
      WorkspaceContainerFacade wsc = repository.getWorkspaceContainer("ws");
      WorkspaceEntry wconf = (WorkspaceEntry)wsc.getComponent(WorkspaceEntry.class);
      final CacheableWorkspaceDataManager cwdm =
         new CacheableWorkspaceDataManager(wconf, wdc, getCacheImpl(), new SystemDataContainerHolder(wdc));
      String idNode = "foo1";
      executeConcurrentReadNWrite(con, cwdm, Mode.READ_FIRST, idNode);
      assertNotNull(cwdm.getItemData(idNode));
      idNode = "foo2";
      executeConcurrentReadNWrite(con, cwdm, Mode.WRITE_FIRST, idNode);
      assertNotNull(cwdm.getItemData(idNode));
   }

   public void testGetChildNodesCount() throws Exception
   {
      MyWorkspaceStorageConnection con = new MyWorkspaceStorageConnection();
      WorkspaceDataContainer wdc = new MyWorkspaceDataContainer(con);
      WorkspaceContainerFacade wsc = repository.getWorkspaceContainer("ws");
      WorkspaceEntry wconf = (WorkspaceEntry)wsc.getComponent(WorkspaceEntry.class);
      final CacheableWorkspaceDataManager cwdm =
         new CacheableWorkspaceDataManager(wconf, wdc, getCacheImpl(), new SystemDataContainerHolder(wdc));
      final NodeData parentNode =
         new PersistedNodeData("testGetChildNodesCount", QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(
            null, "getChildNodesCount")), null, 0, 1, null, null, null);
      assertEquals(0, con.getChildNodesCountCalls.get());
      int result = cwdm.getChildNodesCount(parentNode);
      assertEquals(0, result);
      assertEquals(1, con.getChildNodesCountCalls.get());
      result = cwdm.getChildNodesCount(parentNode);
      assertEquals(0, result);
      assertEquals(1, con.getChildNodesCountCalls.get());
      PlainChangesLog chlog = new PlainChangesLogImpl();
      chlog.add(ItemState.createAddedState(new PersistedNodeData("id-node" + parentNode.getIdentifier(), QPath
         .makeChildPath(parentNode.getQPath(), new InternalQName(null, "node")), parentNode.getIdentifier(), 1, 0,
         Constants.NT_UNSTRUCTURED, new InternalQName[0], null)));
      cwdm.save(new TransactionChangesLog(chlog));
      result = cwdm.getChildNodesCount(parentNode);
      assertEquals(1, result);
      assertEquals(2, con.getChildNodesCountCalls.get());
   }

   public void testGetChildNodesCount2() throws Exception
   {
      MyWorkspaceStorageConnection con = new MyWorkspaceStorageConnection();
      con.childNodesCount = 1;
      WorkspaceDataContainer wdc = new MyWorkspaceDataContainer(con);
      WorkspaceContainerFacade wsc = repository.getWorkspaceContainer("ws");
      WorkspaceEntry wconf = (WorkspaceEntry)wsc.getComponent(WorkspaceEntry.class);
      final CacheableWorkspaceDataManager cwdm =
         new CacheableWorkspaceDataManager(wconf, wdc, getCacheImpl(), new SystemDataContainerHolder(wdc));
      final NodeData parentNode =
         new PersistedNodeData("testGetChildNodesCount2", QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(
            null, "getChildNodesCount")), null, 0, 1, null, null, null);
      assertEquals(0, con.getChildNodesCountCalls.get());
      int result = cwdm.getChildNodesCount(parentNode);
      assertEquals(1, result);
      assertEquals(1, con.getChildNodesCountCalls.get());
      result = cwdm.getChildNodesCount(parentNode);
      assertEquals(1, result);
      assertEquals(1, con.getChildNodesCountCalls.get());
      PlainChangesLog chlog = new PlainChangesLogImpl();
      chlog.add(ItemState.createAddedState(new PersistedNodeData("id-node" + parentNode.getIdentifier(), QPath
         .makeChildPath(parentNode.getQPath(), new InternalQName(null, "node")), parentNode.getIdentifier(), 1, 0,
         Constants.NT_UNSTRUCTURED, new InternalQName[0], null)));
      cwdm.save(new TransactionChangesLog(chlog));
      result = cwdm.getChildNodesCount(parentNode);
      assertEquals(2, result);
      assertEquals(2, con.getChildNodesCountCalls.get());
   }

   /**
    * The cache does not serve the nodes below a node whose owner and permission entries change any more, but the ones
    * which have both of their own, until they are put again after the pass which removes them. It serves the changed
    * node after this pass, and the nodes of another subtree all along.
    */
   public void testNodesBelowAChangedNode() throws Exception
   {
      WorkspaceStorageCache cache = getCacheImpl();
      InternalQName[] none = new InternalQName[0];
      InternalQName[] owneable = {Constants.EXO_OWNEABLE};
      InternalQName[] privilegeable = {Constants.EXO_PRIVILEGEABLE};
      InternalQName[] both = {Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE};
      AccessControlList oldAcl = new AccessControlList("oldOwner", aclEntries("oldEntry"));

      NodeData root =
         new PersistedNodeData(Constants.ROOT_UUID, Constants.ROOT_PATH, null, 1, 0, Constants.NT_UNSTRUCTURED, both,
            oldAcl);
      NodeData parent = putNode(cache, root, "parent", none, oldAcl);
      NodeData a = putNode(cache, parent, "a", none, oldAcl);
      NodeData a1 = putNode(cache, a, "a1", none, oldAcl);
      NodeData a2 = putNode(cache, a1, "a2", none, oldAcl);
      NodeData b = putNode(cache, parent, "b", owneable, new AccessControlList("ownerB", oldAcl.getPermissionEntries()));
      NodeData b1 = putNode(cache, b, "b1", none, b.getACL());
      NodeData c = putNode(cache, parent, "c", privilegeable, new AccessControlList("oldOwner", aclEntries("entryC")));
      NodeData d = putNode(cache, parent, "d", both, new AccessControlList("ownerD", aclEntries("entryD")));
      NodeData other = putNode(cache, root, "other", none, oldAcl);
      NodeData otherChild = putNode(cache, other, "otherChild", none, oldAcl);
      cache.addChildNodes(parent, Arrays.asList(a, b, c, d));
      assertEquals("List of children before the change", 4, cache.getChildNodes(parent).size());

      AccessControlList newAcl = new AccessControlList("newOwner", aclEntries("newEntry"));
      NodeData changed =
         new PersistedNodeData(parent.getIdentifier(), parent.getQPath(), parent.getParentIdentifier(), 1, 0,
            Constants.NT_UNSTRUCTURED, both, newAcl);
      save(cache, ownACLChangesLog(changed));

      for (NodeData node : new NodeData[]{parent, a, a1, a2, b, b1, c})
      {
         assertNull("Node " + node.getQPath().getAsString() + " after the change", cache.get(node.getIdentifier()));
      }
      assertNull("List of children after the change", cache.getChildNodes(parent));
      for (NodeData node : new NodeData[]{d, other, otherChild})
      {
         assertEquals(node.getQPath().getAsString(), node.getACL().dump(), cachedAcl(cache, node.getIdentifier())
            .dump());
      }

      cache.put(a);
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      for (NodeData node : new NodeData[]{a, a1, a2, b, b1, c})
      {
         assertNull("Node " + node.getQPath().getAsString() + " after the pass", cache.get(node.getIdentifier()));
      }
      cache.put(changed);
      cache.put(new PersistedNodeData(a.getIdentifier(), a.getQPath(), a.getParentIdentifier(), 1, 0,
         Constants.NT_UNSTRUCTURED, none, newAcl));
      assertEquals("Changed node", newAcl.dump(), cachedAcl(cache, parent.getIdentifier()).dump());
      assertEquals("Node put after the pass", newAcl.dump(), cachedAcl(cache, a.getIdentifier()).dump());
   }

   /**
    * The cache does not keep a node saved without its permission entries just after a change of these: it cannot tell
    * whether the ones it holds are the former ones.
    */
   public void testNodeSavedAfterAChangeOfItsEntries() throws Exception
   {
      WorkspaceStorageCache cache = getCacheImpl();
      AccessControlList acl = new AccessControlList("owner", aclEntries("entry"));
      NodeData root =
         new PersistedNodeData(Constants.ROOT_UUID, Constants.ROOT_PATH, null, 1, 0, Constants.NT_UNSTRUCTURED,
            new InternalQName[0], acl);
      NodeData node =
         putNode(cache, root, "node", new InternalQName[]{Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE}, acl);
      save(cache, ownACLChangesLog(node));
      assertTrue("The node is in memory", TesterISPNCacheWorkspaceStorageCache.hasInMemory(cache, node
         .getIdentifier()));

      PlainChangesLog chlog = new PlainChangesLogImpl();
      chlog.add(new ItemState(node, ItemState.MIXIN_CHANGED, false, null));
      save(cache, chlog);
      assertFalse("The node is in memory after its save", TesterISPNCacheWorkspaceStorageCache.hasInMemory(cache, node
         .getIdentifier()));
   }

   /**
    * A cache that starts with the entries of another server does not serve the nodes below a node just changed.
    */
   public void testCacheStartedWithTheEntriesOfAnotherServer() throws Exception
   {
      WorkspaceStorageCache cache = getCacheImpl();
      AccessControlList acl = new AccessControlList("owner", aclEntries("entry"));
      NodeData root =
         new PersistedNodeData(Constants.ROOT_UUID, Constants.ROOT_PATH, null, 1, 0, Constants.NT_UNSTRUCTURED,
            new InternalQName[0], acl);
      NodeData parent = putNode(cache, root, "parent", new InternalQName[]{Constants.EXO_PRIVILEGEABLE}, acl);
      NodeData child = putNode(cache, parent, "child", new InternalQName[0], acl);
      save(cache, ownACLChangesLog(parent));

      WorkspaceStorageCache started = getCacheImpl();
      assertTrue("The cache starts with the child", TesterISPNCacheWorkspaceStorageCache.hasInMemory(started, child
         .getIdentifier()));
      assertNull("Child of the changed node", started.get(child.getIdentifier()));
   }

   /**
    * A changes log removing exo:privilegeable from two nodes does not scan the cache. One scan, after the save, removes
    * the nodes below both.
    */
   public void testRemovalFromTwoNodesScansTheCacheOnceAfterTheSave() throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
      InternalQName[] none = new InternalQName[0];
      AccessControlList parentAcl = new AccessControlList("parentOwner", aclEntries("parentEntry"));
      AccessControlList ownAcl = new AccessControlList("parentOwner", aclEntries("ownEntry"));
      NodeData root =
         new PersistedNodeData(Constants.ROOT_UUID, Constants.ROOT_PATH, null, 1, 0, Constants.NT_UNSTRUCTURED, none,
            parentAcl);
      NodeData parent = putNode(cache, root, "removalParent", none, parentAcl);

      PlainChangesLog chlog = new PlainChangesLogImpl();
      List<String> childIds = new ArrayList<String>();
      for (int i = 0; i < 2; i++)
      {
         NodeData node =
            putNode(cache, parent, "removalNode" + i, new InternalQName[]{Constants.EXO_PRIVILEGEABLE}, ownAcl);
         childIds.add(putNode(cache, node, "child", none, ownAcl).getIdentifier());
         chlog.add(ItemState.createDeletedState(new PersistedPropertyData(node.getIdentifier() + "Permissions", QPath
            .makeChildPath(node.getQPath(), Constants.EXO_PERMISSIONS), node.getIdentifier(), 1, PropertyType.STRING,
            true, new ArrayList<ValueData>(), new SimplePersistedSize(0))));
         chlog.add(new ItemState(new PersistedNodeData(node.getIdentifier(), node.getQPath(), node
            .getParentIdentifier(), 1, 0, Constants.NT_UNSTRUCTURED, none, ownAcl), ItemState.MIXIN_CHANGED, false,
            null));
      }
      cache.scans.set(0);
      save(cache, chlog);
      for (String childId : childIds)
      {
         assertNull("Child of a changed node", cache.get(childId));
      }
      assertEquals("Scans of the cache in the save", 0, cache.scans.get());

      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      for (String childId : childIds)
      {
         assertNull("Child of a changed node after the pass", cache.get(childId));
      }
      assertEquals("Scans of the cache after the save", 1, cache.scans.get());
   }

   /**
    * The cache serves a node just added with its own permission entries: nothing below it is read again.
    */
   public void testNewNodeGettingItsOwnEntriesIsServed() throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
      // the changes of the other tests of the class are in the region of the cache
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      cache.scans.set(0);
      String prefix = IdGenerator.generate();
      AccessControlList parentAcl = new AccessControlList("parentOwner", aclEntries("parentEntry"));
      AccessControlList ownAcl = new AccessControlList("parentOwner", aclEntries("ownEntry"));

      String parentId = prefix + "additionParent";
      NodeData parent =
         new PersistedNodeData(parentId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, parentId)),
            Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, new InternalQName[0], parentAcl);
      cache.put(parent);

      String id = prefix + "addedNode";
      QPath path = QPath.makeChildPath(parent.getQPath(), new InternalQName(null, id));
      PlainChangesLog chlog = new PlainChangesLogImpl();
      chlog.add(new ItemState(new PersistedNodeData(id, path, parentId, 1, 0, Constants.NT_UNSTRUCTURED,
         new InternalQName[0], parentAcl), ItemState.ADDED, false, null));
      chlog.add(new ItemState(new PersistedNodeData(id, path, parentId, 1, 0, Constants.NT_UNSTRUCTURED,
         new InternalQName[]{Constants.EXO_PRIVILEGEABLE}, ownAcl), ItemState.MIXIN_CHANGED, false, null));
      chlog.add(ItemState.createAddedState(new PersistedPropertyData(id + "Permissions", QPath.makeChildPath(path,
         Constants.EXO_PERMISSIONS), id, 1, PropertyType.STRING, true, new ArrayList<ValueData>(),
         new SimplePersistedSize(0))));
      save(cache, chlog);

      assertEquals("ACL of the added node", ownAcl.dump(), cachedAcl(cache, id).dump());
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(cache);
      assertEquals("Scans of the cache", 0, cache.scans.get());
   }

   /**
    * An added node gets the ACL it inherits from its cached parent, whatever the changes log carries. It is not cached
    * when the cache does not hold its parent, unless its whole ACL is its own.
    */
   public void testAddedNodesInheritTheACLOfTheCachedParent() throws Exception
   {
      WorkspaceStorageCache cache = getCacheImpl();
      InternalQName[] none = new InternalQName[0];
      InternalQName[] both = {Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE};
      AccessControlList parentAcl = new AccessControlList("parentOwner", aclEntries("parentEntry"));
      AccessControlList logAcl = new AccessControlList("logOwner", aclEntries("logEntry"));

      String prefix = IdGenerator.generate();
      PlainChangesLog chlog = new PlainChangesLogImpl();
      for (String parentId : new String[]{prefix + "cachedParent", prefix + "unknownParent"})
      {
         NodeData parent =
            new PersistedNodeData(parentId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, parentId)),
               Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, both, parentAcl);
         if (parentId.endsWith("cachedParent"))
         {
            cache.put(parent);
         }
         chlog.add(ItemState.createAddedState(new PersistedNodeData(parentId + "Inheriting", QPath.makeChildPath(
            parent.getQPath(), new InternalQName(null, "inheriting")), parentId, 1, 0, Constants.NT_UNSTRUCTURED, none,
            logAcl)));
         chlog.add(ItemState.createAddedState(new PersistedNodeData(parentId + "Own", QPath.makeChildPath(
            parent.getQPath(), new InternalQName(null, "own")), parentId, 1, 1, Constants.NT_UNSTRUCTURED, both,
            logAcl)));
      }
      cache.onSaveItems(new TransactionChangesLog(chlog));

      assertEquals("ACL inherited", parentAcl.dump(), cachedAcl(cache, prefix + "cachedParentInheriting").dump());
      assertEquals("Own ACL", logAcl.dump(), cachedAcl(cache, prefix + "cachedParentOwn").dump());
      assertNull("Node inheriting from an unknown parent", cache.get(prefix + "unknownParentInheriting"));
      assertEquals("Own ACL below an unknown parent", logAcl.dump(), cachedAcl(cache, prefix + "unknownParentOwn")
         .dump());
   }

   /**
    * A saved node whose own entries the changes log does not change keeps the ones the cache holds. It is not cached
    * when the cache does not hold them.
    */
   public void testSavedNodesKeepTheOwnEntriesOfTheCache() throws Exception
   {
      WorkspaceStorageCache cache = getCacheImpl();
      InternalQName[] none = new InternalQName[0];
      InternalQName[] privilegeable = {Constants.EXO_PRIVILEGEABLE};
      AccessControlList parentAcl = new AccessControlList("parentOwner", aclEntries("parentEntry"));
      AccessControlList cachedAcl = new AccessControlList("parentOwner", aclEntries("cachedEntry"));
      AccessControlList logAcl = new AccessControlList("parentOwner", aclEntries("logEntry"));

      String prefix = IdGenerator.generate();
      String parentId = prefix + "ownParent";
      QPath parentPath = QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, parentId));
      cache.put(new PersistedNodeData(parentId, parentPath, Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, none,
         parentAcl));
      PlainChangesLog chlog = new PlainChangesLogImpl();
      for (String id : new String[]{prefix + "privilegeable", prefix + "plain", prefix + "unknown"})
      {
         QPath path = QPath.makeChildPath(parentPath, new InternalQName(null, id));
         if (!id.endsWith("unknown"))
         {
            boolean plain = id.endsWith("plain");
            cache.put(new PersistedNodeData(id, path, parentId, 1, 0, Constants.NT_UNSTRUCTURED, plain ? none
               : privilegeable, plain ? parentAcl : cachedAcl));
         }
         chlog.add(new ItemState(new PersistedNodeData(id, path, parentId, 1, 0, Constants.NT_UNSTRUCTURED,
            privilegeable, logAcl), ItemState.MIXIN_CHANGED, false, null));
      }
      cache.onSaveItems(new TransactionChangesLog(chlog));

      assertEquals("Own entries", cachedAcl.dump(), cachedAcl(cache, prefix + "privilegeable").dump());
      assertNull("Node the cache holds without entries of its own", cache.get(prefix + "plain"));
      assertNull("Node the cache does not hold", cache.get(prefix + "unknown"));
   }

   /**
    * A changes log giving a node the owner and the permission entries it has.
    */
   private static PlainChangesLog ownACLChangesLog(NodeData node)
   {
      PlainChangesLog chlog = new PlainChangesLogImpl();
      chlog.add(new ItemState(node, ItemState.MIXIN_CHANGED, false, null));
      for (InternalQName name : new InternalQName[]{Constants.EXO_OWNER, Constants.EXO_PERMISSIONS})
      {
         chlog.add(ItemState.createAddedState(new PersistedPropertyData(node.getIdentifier() + name.getName(), QPath
            .makeChildPath(node.getQPath(), name), node.getIdentifier(), 1, PropertyType.STRING, true,
            new ArrayList<ValueData>(), new SimplePersistedSize(0))));
      }
      return chlog;
   }

   /**
    * A cache counting the scans of its entries.
    */
   private static class ScanCountingCache extends ISPNCacheWorkspaceStorageCache
   {
      private final AtomicInteger scans = new AtomicInteger();

      ScanCountingCache(WorkspaceEntry workspaceEntry) throws Exception
      {
         super(workspaceEntry, new ConfigurationManagerImpl());
      }

      @Override
      protected CacheSet<Map.Entry<CacheKey, Object>> cachedEntries()
      {
         scans.incrementAndGet();
         return super.cachedEntries();
      }
   }

   /**
    * Puts in the cache a child of the given node. The tests of the class share the cache region of the workspace, and
    * putting a node keeps the one already in the region: each node has an identifier of its own.
    */
   private static NodeData putNode(WorkspaceStorageCache cache, NodeData parent, String name, InternalQName[] mixins,
      AccessControlList acl)
   {
      String id = IdGenerator.generate();
      NodeData node =
         new PersistedNodeData(id, QPath.makeChildPath(parent.getQPath(), new InternalQName(null, name), 1, id), parent
            .getIdentifier(), 1, 0, Constants.NT_UNSTRUCTURED, mixins, acl);
      cache.put(node);
      assertEquals("ACL of the node put", acl.dump(), cachedAcl(cache, id).dump());
      return node;
   }

   /**
    * Has the cache receive a changes log as a save gives it.
    */
   private static void save(WorkspaceStorageCache cache, PlainChangesLog chlog)
   {
      TransactionChangesLog log = new TransactionChangesLog(chlog);
      WorkspaceStorageCache.StorageAccess access = cache.startStorageAccess();
      cache.onSaveItems(log);
      access.committed(log);
      access.end();
   }

   private static AccessControlList cachedAcl(WorkspaceStorageCache cache, String id)
   {
      NodeData cached = (NodeData)cache.get(id);
      assertNotNull("Node " + id + " is not in the cache", cached);
      return cached.getACL();
   }

   private static List<AccessControlEntry> aclEntries(String identity)
   {
      List<AccessControlEntry> entries = new ArrayList<AccessControlEntry>();
      entries.add(new AccessControlEntry(identity, PermissionType.READ));
      return entries;
   }

   /**
    * @param con
    * @param cwdm
    * @param mode
    * @param idNode
    * @throws InterruptedException
    */
   private void executeConcurrentReadNWrite(MyWorkspaceStorageConnection con, final CacheableWorkspaceDataManager cwdm,
      final Mode mode, final String idNode) throws InterruptedException
   {
      final CountDownLatch goSignal = con.setMode(mode);
      final AtomicReference<Exception> ex = new AtomicReference<Exception>();
      final CountDownLatch startSignal = new CountDownLatch(1);
      final CountDownLatch doneSignal = new CountDownLatch(2);
      Thread writer = new Thread()
      {
         public void run()
         {
            try
            {
               startSignal.await();
               PlainChangesLog chlog = new PlainChangesLogImpl();
               chlog.add(ItemState.createAddedState(new PersistedNodeData(idNode, Constants.ROOT_PATH, "parent-id", 1,
                  0, Constants.NT_UNSTRUCTURED, null, null)));

               if (mode == Mode.READ_FIRST)
               {
                  try
                  {
                     goSignal.await();
                  }
                  catch (InterruptedException e)
                  {
                     Thread.currentThread().interrupt();
                  }
               }

               cwdm.save(new TransactionChangesLog(chlog));
            }
            catch (Exception e)
            {
               ex.set(e);
            }
            finally
            {
               if (mode == Mode.WRITE_FIRST)
                  goSignal.countDown();
               doneSignal.countDown();
            }
         }
      };
      writer.start();
      Thread reader = new Thread()
      {
         public void run()
         {
            try
            {
               startSignal.await();
               cwdm.getItemData(idNode);
            }
            catch (Exception e)
            {
               ex.set(e);
            }
            finally
            {
               if (mode == Mode.READ_FIRST)
                  goSignal.countDown();
               doneSignal.countDown();
            }
         }
      };
      reader.start();
      startSignal.countDown();
      doneSignal.await();
      assertNull(ex.get());
   }

   private static enum Mode {
      READ_FIRST, WRITE_FIRST;
   }

   private static class MyWorkspaceStorageConnection implements WorkspaceStorageConnection
   {

      private Mode mode;

      private CountDownLatch goSignal;

      public CountDownLatch setMode(Mode mode)
      {
         this.mode = mode;
         this.goSignal = new CountDownLatch(1);
         return goSignal;
      }

      public void add(NodeData data) throws RepositoryException, UnsupportedOperationException,
         InvalidItemStateException, IllegalStateException
      {
         childNodesCount++;
      }

      public void add(PropertyData data, ChangedSizeHandler sizeHandler) throws RepositoryException,
         UnsupportedOperationException, InvalidItemStateException, IllegalStateException
      {
      }

      public void close() throws IllegalStateException, RepositoryException
      {
      }

      public void commit() throws IllegalStateException, RepositoryException
      {
      }

      public void delete(NodeData data) throws RepositoryException, UnsupportedOperationException,
         InvalidItemStateException, IllegalStateException
      {
      }

      public void delete(PropertyData data, ChangedSizeHandler sizeHandler) throws RepositoryException,
         UnsupportedOperationException, InvalidItemStateException, IllegalStateException
      {
      }

      public int childNodesCount = 0;

      public AtomicInteger getChildNodesCountCalls = new AtomicInteger();

      public int getChildNodesCount(NodeData parent) throws RepositoryException
      {
         getChildNodesCountCalls.incrementAndGet();
         return childNodesCount;
      }

      public List<NodeData> getChildNodesData(NodeData parent) throws RepositoryException, IllegalStateException
      {
         return null;
      }

      public List<PropertyData> getChildPropertiesData(NodeData parent) throws RepositoryException,
         IllegalStateException
      {
         return null;
      }

      public List<PropertyData> getChildPropertiesData(NodeData parent, List<QPathEntryFilter> pattern)
         throws RepositoryException, IllegalStateException
      {
         return null;
      }

      public ItemData getItemData(NodeData parentData, QPathEntry name, ItemType itemType) throws RepositoryException,
         IllegalStateException
      {
         return null;
      }

      public ItemData getItemData(String identifier) throws RepositoryException, IllegalStateException
      {
         if (mode == Mode.WRITE_FIRST)
         {
            try
            {
               goSignal.await();
            }
            catch (InterruptedException e)
            {
               Thread.currentThread().interrupt();
            }
         }
         return null;
      }

      public List<PropertyData> getReferencesData(String nodeIdentifier) throws RepositoryException,
         IllegalStateException, UnsupportedOperationException
      {
         return null;
      }

      public boolean isOpened()
      {
         return true;
      }

      public List<PropertyData> listChildPropertiesData(NodeData parent) throws RepositoryException,
         IllegalStateException
      {
         return null;
      }

      public void rename(NodeData data) throws RepositoryException, UnsupportedOperationException,
         InvalidItemStateException, IllegalStateException
      {
      }

      public void rollback() throws IllegalStateException, RepositoryException
      {
      }

      public void prepare() throws IllegalStateException, RepositoryException
      {
      }

      public void update(NodeData data) throws RepositoryException, UnsupportedOperationException,
         InvalidItemStateException, IllegalStateException
      {
      }

      public void update(PropertyData data, ChangedSizeHandler sizeHandler) throws RepositoryException,
         UnsupportedOperationException, InvalidItemStateException, IllegalStateException
      {
      }

      public int getLastOrderNumber(NodeData parent) throws RepositoryException
      {
         return -1;
      }

      public List<NodeData> getChildNodesData(NodeData parent, List<QPathEntryFilter> pattern)
         throws RepositoryException, IllegalStateException
      {
         return getChildNodesData(parent);
      }

      public boolean getChildNodesDataByPage(NodeData parent, int fromOrderNum, int offset, int pageSize, List<NodeData> childs)
         throws RepositoryException
      {
         return false;
      }

      /**
       * @see org.exoplatform.services.jcr.storage.WorkspaceStorageConnection#getACLHolders()
       */
      public List<ACLHolder> getACLHolders() throws RepositoryException, IllegalStateException,
         UnsupportedOperationException
      {
         return null;
      }

      /**
       * @see org.exoplatform.services.jcr.storage.WorkspaceStorageConnection#getNodesCount()
       */
      public long getNodesCount() throws RepositoryException
      {
         throw new UnsupportedOperationException();
      }

      public boolean hasItemData(NodeData parentData, QPathEntry name, ItemType itemType) throws RepositoryException,
         IllegalStateException
      {
         return getItemData(parentData, name, itemType) != null;
      }

      public long getWorkspaceDataSize() throws RepositoryException
      {
         return 0;
      }

      public long getNodeDataSize(String parentId) throws RepositoryException
      {
         return 0;
      }

   };

   private static class MyWorkspaceDataContainer extends WorkspaceDataContainerBase
   {

      private WorkspaceStorageConnection con;

      public MyWorkspaceDataContainer(WorkspaceStorageConnection con)
      {
         this.con = con;
      }

      public boolean isCheckSNSNewConnection()
      {
         return false;
      }

      public boolean isSame(WorkspaceDataContainer another)
      {
         return false;
      }

      public WorkspaceStorageConnection openConnection() throws RepositoryException
      {
         return con;
      }

      public WorkspaceStorageConnection openConnection(boolean readOnly) throws RepositoryException
      {
         return con;
      }

      public WorkspaceStorageConnection reuseConnection(WorkspaceStorageConnection original) throws RepositoryException
      {
         return con;
      }

      public String getInfo()
      {
         return "MyWorkspaceDataContainer";
      }

      public String getName()
      {
         return "MyWorkspaceDataContainer";
      }

      public String getStorageVersion()
      {
         return "0";
      }

      public String getUniqueName()
      {
         return "MyWorkspaceDataContainer";
      }
   };
}