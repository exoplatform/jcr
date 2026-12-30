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
import org.exoplatform.services.jcr.impl.storage.SystemDataContainerHolder;
import org.exoplatform.services.jcr.impl.storage.WorkspaceDataContainerBase;
import org.exoplatform.services.jcr.infinispan.CacheKey;
import org.exoplatform.services.jcr.storage.WorkspaceDataContainer;
import org.exoplatform.services.jcr.storage.WorkspaceStorageConnection;
import org.exoplatform.services.jcr.util.IdGenerator;
import org.infinispan.CacheSet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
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
    * The cached ACL of each child of a node whose ACL changes is computed from the ACL of that node, whatever the
    * other children are: those inheriting it, those with their own owner and those with their own permission entries,
    * each with a child of its own.
    */
   public void testChildsACLComputedFromParentACL() throws Exception
   {
      assertChildsACLComputedFromParentACL(ChildsCache.LIST);
   }

   /**
    * Same as {@link #testChildsACLComputedFromParentACL()}, the children being found by scanning the cache since
    * the list of children of the node is not cached.
    */
   public void testChildsACLComputedFromParentACLWithoutChildsList() throws Exception
   {
      assertChildsACLComputedFromParentACL(ChildsCache.NONE);
   }

   /**
    * Same as {@link #testChildsACLComputedFromParentACL()}, the cache holding the number of children of the node and
    * of each child having one, and no list of children.
    */
   public void testChildsACLComputedFromParentACLWithChildsCountOnly() throws Exception
   {
      assertChildsACLComputedFromParentACL(ChildsCache.COUNT);
   }

   /**
    * Same as {@link #testChildsACLComputedFromParentACL()}, over a subtree of several levels: below the node whose ACL
    * changes, a node holds the list of its children, their number only or nothing of them, one under the other. The
    * list of children of the node whose ACL changes is cached.
    */
   public void testChildsACLComputedThroughNodesOfEachChildsCacheWithChildsList() throws Exception
   {
      assertChildsACLComputedThroughNodesOfEachChildsCache(ChildsCache.LIST);
   }

   /**
    * Same as {@link #testChildsACLComputedThroughNodesOfEachChildsCacheWithChildsList()}, the cache holding the number
    * of children of the node whose ACL changes, and no list of them.
    */
   public void testChildsACLComputedThroughNodesOfEachChildsCacheWithChildsCountOnly() throws Exception
   {
      assertChildsACLComputedThroughNodesOfEachChildsCache(ChildsCache.COUNT);
   }

   /**
    * A changes log removing exo:privilegeable from two nodes whose lists of children are not cached scans the cache
    * once.
    */
   public void testRemovalFromTwoNodesScansTheCacheOnce() throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
      InternalQName[] none = new InternalQName[0];
      String prefix = IdGenerator.generate();
      AccessControlList parentAcl = new AccessControlList("parentOwner", aclEntries("parentEntry"));
      AccessControlList ownAcl = new AccessControlList("parentOwner", aclEntries("ownEntry"));

      String parentId = prefix + "removalParent";
      NodeData parent =
         new PersistedNodeData(parentId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, parentId)),
            Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, none, parentAcl);
      cache.put(parent);

      PlainChangesLog chlog = new PlainChangesLogImpl();
      List<String> childIds = new ArrayList<String>();
      for (int i = 0; i < 2; i++)
      {
         String id = prefix + "removalNode" + i;
         QPath path = QPath.makeChildPath(parent.getQPath(), new InternalQName(null, id));
         cache.put(new PersistedNodeData(id, path, parentId, 1, i, Constants.NT_UNSTRUCTURED,
            new InternalQName[]{Constants.EXO_PRIVILEGEABLE}, ownAcl));
         String childId = id + "Child";
         cache.put(new PersistedNodeData(childId, QPath.makeChildPath(path, new InternalQName(null, childId)), id, 1, 0,
            Constants.NT_UNSTRUCTURED, none, ownAcl));
         childIds.add(childId);
         chlog.add(ItemState.createDeletedState(new PersistedPropertyData(id + "Permissions", QPath.makeChildPath(path,
            Constants.EXO_PERMISSIONS), id, 1, PropertyType.STRING, true, new ArrayList<ValueData>(),
            new SimplePersistedSize(0))));
         chlog.add(new ItemState(new PersistedNodeData(id, path, parentId, 1, i, Constants.NT_UNSTRUCTURED, none,
            ownAcl), ItemState.MIXIN_CHANGED, false, null));
      }
      cache.scans.set(0);
      cache.onSaveItems(new TransactionChangesLog(chlog));

      for (String childId : childIds)
      {
         assertEquals("ACL of " + childId, parentAcl.dump(), cachedAcl(cache, childId).dump());
      }
      assertEquals("Scans of the cache", 1, cache.scans.get());
   }

   /**
    * A changes log adding a node, then giving it its own permission entries, does not scan the cache.
    */
   public void testNewNodeGettingItsOwnEntriesDoesNotScanTheCache() throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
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
      cache.scans.set(0);
      cache.onSaveItems(new TransactionChangesLog(chlog));

      assertEquals("ACL of the added node", ownAcl.dump(), cachedAcl(cache, id).dump());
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
    * What the cache holds of the children of a node: their list, their number only or nothing.
    */
   private static enum ChildsCache {
      LIST, COUNT, NONE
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

   private void assertChildsACLComputedFromParentACL(ChildsCache childsCache) throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
      InternalQName[] none = new InternalQName[0];
      InternalQName[] owneable = new InternalQName[]{Constants.EXO_OWNEABLE};
      InternalQName[] privilegeable = new InternalQName[]{Constants.EXO_PRIVILEGEABLE};
      InternalQName[] both = new InternalQName[]{Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE};

      // The tests of the class share the cache region of the workspace, and putting a node keeps the one already in
      // the region: every run takes ids and names of its own
      String prefix = IdGenerator.generate();

      List<AccessControlEntry> oldEntries = aclEntries("oldEntry");
      List<AccessControlEntry> newEntries = aclEntries("newEntry");
      AccessControlList oldAcl = new AccessControlList("oldOwner", oldEntries);
      AccessControlList newAcl = new AccessControlList("newOwner", newEntries);

      String parentId = prefix + "aclParent";
      NodeData parent =
         new PersistedNodeData(parentId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, parentId)),
            Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, none, oldAcl);
      cache.put(parent);

      // the ACL of each node before the change and the expected one after it, by node id
      Map<String, AccessControlList> before = new LinkedHashMap<String, AccessControlList>();
      Map<String, AccessControlList> expected = new LinkedHashMap<String, AccessControlList>();
      List<NodeData> childs = new ArrayList<NodeData>();
      Map<NodeData, NodeData> grandChilds = new LinkedHashMap<NodeData, NodeData>();

      // inheriting
      addAclNode(parent, prefix + "aclChildA", none, oldAcl, newAcl, 0, true, childs, grandChilds, before, expected);
      // own owner
      AccessControlList ownerB = new AccessControlList("ownerB", oldEntries);
      addAclNode(parent, prefix + "aclChildB", owneable, ownerB, new AccessControlList("ownerB", newEntries), 1, true,
         childs, grandChilds, before, expected);
      // own permission entries
      AccessControlList entriesC = new AccessControlList("oldOwner", aclEntries("entriesC"));
      addAclNode(parent, prefix + "aclChildC", privilegeable, entriesC, new AccessControlList("newOwner",
         aclEntries("entriesC")), 2, true, childs, grandChilds, before, expected);
      // own owner
      AccessControlList ownerD = new AccessControlList("ownerD", oldEntries);
      addAclNode(parent, prefix + "aclChildD", owneable, ownerD, new AccessControlList("ownerD", newEntries), 3, false,
         childs, grandChilds, before, expected);
      // own permission entries
      AccessControlList entriesE = new AccessControlList("oldOwner", aclEntries("entriesE"));
      addAclNode(parent, prefix + "aclChildE", privilegeable, entriesE, new AccessControlList("newOwner",
         aclEntries("entriesE")), 4, false, childs, grandChilds, before, expected);
      // inheriting
      addAclNode(parent, prefix + "aclChildF", none, oldAcl, newAcl, 5, false, childs, grandChilds, before, expected);
      // own owner and own permission entries: nothing changes for it, nor for its child
      AccessControlList ownerAndEntriesG = new AccessControlList("ownerG", aclEntries("entriesG"));
      addAclNode(parent, prefix + "aclChildG", both, ownerAndEntriesG, ownerAndEntriesG, 6, true, childs, grandChilds,
         before, expected);

      if (childsCache == ChildsCache.LIST)
      {
         cache.addChildNodes(parent, childs);
         for (Map.Entry<NodeData, NodeData> entry : grandChilds.entrySet())
         {
            cache.addChildNodes(entry.getKey(), Collections.singletonList(entry.getValue()));
         }
         // a node with no child has an empty list of children
         for (NodeData child : childs)
         {
            if (!grandChilds.containsKey(child))
            {
               cache.addChildNodes(child, Collections.<NodeData> emptyList());
            }
         }
         for (NodeData grandChild : grandChilds.values())
         {
            cache.addChildNodes(grandChild, Collections.<NodeData> emptyList());
         }
      }
      else
      {
         for (NodeData child : childs)
         {
            cache.put(child);
         }
         for (NodeData grandChild : grandChilds.values())
         {
            cache.put(grandChild);
         }
         if (childsCache == ChildsCache.COUNT)
         {
            cache.addChildNodesCount(parent, childs.size());
            for (NodeData child : grandChilds.keySet())
            {
               cache.addChildNodesCount(child, 1);
            }
            assertEquals("Number of children of the node", childs.size(), cache.getChildNodesCount(parent));
            assertNull("List of children of the node", cache.getChildNodes(parent));
         }
      }

      // the nodes hold the ACL they were put with: nothing of an earlier run is in the way
      assertEquals("ACL of the node before the change", oldAcl.dump(), cachedAcl(cache, parentId).dump());
      for (Map.Entry<String, AccessControlList> entry : before.entrySet())
      {
         assertEquals("ACL of " + entry.getKey() + " before the change", entry.getValue().dump(),
            cachedAcl(cache, entry.getKey()).dump());
      }

      // the ACL of the node changes
      NodeData changedParent =
         new PersistedNodeData(parent.getIdentifier(), parent.getQPath(), parent.getParentIdentifier(), 1, 0,
            Constants.NT_UNSTRUCTURED, both, newAcl);
      PlainChangesLog chlog = ownACLChangesLog(changedParent);
      cache.scans.set(0);
      cache.onSaveItems(new TransactionChangesLog(chlog));

      assertEquals("ACL of the node", newAcl.dump(), cachedAcl(cache, parentId).dump());
      for (Map.Entry<String, AccessControlList> entry : expected.entrySet())
      {
         assertEquals("ACL of " + entry.getKey(), entry.getValue().dump(), cachedAcl(cache, entry.getKey()).dump());
      }
      // the cache is not scanned when each node has its list of children, and once otherwise
      assertEquals("Scans of the cache", childsCache == ChildsCache.LIST ? 0 : 1, cache.scans.get());
   }

   private void assertChildsACLComputedThroughNodesOfEachChildsCache(ChildsCache rootChildsCache) throws Exception
   {
      ScanCountingCache cache = new ScanCountingCache(workspaceEntry());
      InternalQName[] none = new InternalQName[0];
      InternalQName[] owneable = new InternalQName[]{Constants.EXO_OWNEABLE};
      InternalQName[] privilegeable = new InternalQName[]{Constants.EXO_PRIVILEGEABLE};

      // The tests of the class share the cache region of the workspace, and putting a node keeps the one already in
      // the region: every run takes ids and names of its own
      String prefix = IdGenerator.generate();

      AccessControlList beforeAcl = new AccessControlList("ownerBefore", aclEntries("entryBefore"));
      AccessControlList afterAcl = new AccessControlList("ownerAfter", aclEntries("entryAfter"));

      // the ACL of each node before the change and the expected one after it, by node id
      Map<String, AccessControlList> before = new LinkedHashMap<String, AccessControlList>();
      Map<String, AccessControlList> expected = new LinkedHashMap<String, AccessControlList>();

      String rootId = prefix + "deepRoot";
      NodeData root =
         new PersistedNodeData(rootId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, rootId)),
            Constants.ROOT_UUID, 1, 0, Constants.NT_UNSTRUCTURED, none, beforeAcl);
      cache.put(root);

      // a chain of nodes inheriting the ACL
      NodeData a = putAclNode(cache, root, prefix + "deepA", none, beforeAcl, afterAcl, 0, before, expected);
      NodeData a1 = putAclNode(cache, a, prefix + "deepA1", none, beforeAcl, afterAcl, 0, before, expected);
      NodeData a2 = putAclNode(cache, a1, prefix + "deepA2", none, beforeAcl, afterAcl, 0, before, expected);
      NodeData a3 = putAclNode(cache, a2, prefix + "deepA3", none, beforeAcl, afterAcl, 0, before, expected);
      NodeData a4 = putAclNode(cache, a3, prefix + "deepA4", none, beforeAcl, afterAcl, 0, before, expected);
      // own permission entries, with two children inheriting from it, one of them with a child with its own owner,
      // that has a child inheriting from it
      AccessControlList entriesB = new AccessControlList("ownerBefore", aclEntries("entriesB"));
      AccessControlList entriesBAfter = new AccessControlList("ownerAfter", aclEntries("entriesB"));
      NodeData b =
         putAclNode(cache, root, prefix + "deepB", privilegeable, entriesB, entriesBAfter, 1, before, expected);
      NodeData b1 = putAclNode(cache, b, prefix + "deepB1", none, entriesB, entriesBAfter, 0, before, expected);
      NodeData b2 = putAclNode(cache, b, prefix + "deepB2", none, entriesB, entriesBAfter, 1, before, expected);
      AccessControlList ownerB11 = new AccessControlList("ownerB11", aclEntries("entryBefore"));
      AccessControlList ownerB11After = new AccessControlList("ownerB11", aclEntries("entriesB"));
      NodeData b11 =
         putAclNode(cache, b1, prefix + "deepB11", owneable, ownerB11, ownerB11After, 0, before, expected);
      NodeData b111 = putAclNode(cache, b11, prefix + "deepB111", none, ownerB11, ownerB11After, 0, before, expected);
      // a node of another subtree, which keeps its ACL
      String otherId = prefix + "deepOther";
      NodeData other =
         new PersistedNodeData(otherId, QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(null, otherId)),
            Constants.ROOT_UUID, 1, 1, Constants.NT_UNSTRUCTURED, none, beforeAcl);
      cache.put(other);
      NodeData otherChild = putAclNode(cache, other, prefix + "deepOtherChild", none, beforeAcl, beforeAcl, 0, before,
         expected);

      // what the cache holds of the children of each node
      cacheChilds(cache, root, rootChildsCache, a, b);
      cacheChilds(cache, a, ChildsCache.COUNT, a1);
      cacheChilds(cache, a1, ChildsCache.LIST, a2);
      cacheChilds(cache, a2, ChildsCache.NONE, a3);
      cacheChilds(cache, a3, ChildsCache.COUNT, a4);
      cacheChilds(cache, a4, ChildsCache.COUNT);
      cacheChilds(cache, b, ChildsCache.NONE, b1, b2);
      cacheChilds(cache, b1, ChildsCache.COUNT, b11);
      cacheChilds(cache, b2, ChildsCache.COUNT);
      cacheChilds(cache, b11, ChildsCache.LIST, b111);
      cacheChilds(cache, b111, ChildsCache.NONE);
      cacheChilds(cache, other, ChildsCache.COUNT, otherChild);

      assertEquals("ACL of the node before the change", beforeAcl.dump(), cachedAcl(cache, rootId).dump());
      for (Map.Entry<String, AccessControlList> entry : before.entrySet())
      {
         assertEquals("ACL of " + entry.getKey() + " before the change", entry.getValue().dump(),
            cachedAcl(cache, entry.getKey()).dump());
      }

      // the ACL of the node changes
      NodeData changedRoot =
         new PersistedNodeData(root.getIdentifier(), root.getQPath(), root.getParentIdentifier(), 1, 0,
            Constants.NT_UNSTRUCTURED, new InternalQName[]{Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE},
            afterAcl);
      PlainChangesLog chlog = ownACLChangesLog(changedRoot);
      cache.scans.set(0);
      cache.onSaveItems(new TransactionChangesLog(chlog));

      assertEquals("ACL of the node", afterAcl.dump(), cachedAcl(cache, rootId).dump());
      for (Map.Entry<String, AccessControlList> entry : expected.entrySet())
      {
         assertEquals("ACL of " + entry.getKey(), entry.getValue().dump(), cachedAcl(cache, entry.getKey()).dump());
      }
      assertEquals("Scans of the cache", 1, cache.scans.get());
   }

   /**
    * Puts a child of the given node and registers its ACL before the change and the expected one after it.
    */
   private static NodeData putAclNode(WorkspaceStorageCache cache, NodeData parent, String id, InternalQName[] mixins,
      AccessControlList acl, AccessControlList expectedAcl, int order, Map<String, AccessControlList> before,
      Map<String, AccessControlList> expected)
   {
      NodeData node =
         new PersistedNodeData(id, QPath.makeChildPath(parent.getQPath(), new InternalQName(null, id)),
            parent.getIdentifier(), 1, order, Constants.NT_UNSTRUCTURED, mixins, acl);
      cache.put(node);
      before.put(id, acl);
      expected.put(id, expectedAcl);
      return node;
   }

   /**
    * Has the cache hold the given kind of what it holds of the children of a node.
    */
   private static void cacheChilds(WorkspaceStorageCache cache, NodeData parent, ChildsCache childsCache,
      NodeData... childs)
   {
      if (childsCache == ChildsCache.LIST)
      {
         cache.addChildNodes(parent, Arrays.asList(childs));
         assertNotNull("List of children of " + parent.getIdentifier(), cache.getChildNodes(parent));
      }
      else if (childsCache == ChildsCache.COUNT)
      {
         cache.addChildNodesCount(parent, childs.length);
         assertEquals("Number of children of " + parent.getIdentifier(), childs.length,
            cache.getChildNodesCount(parent));
         assertNull("List of children of " + parent.getIdentifier(), cache.getChildNodes(parent));
      }
   }

   private static AccessControlList cachedAcl(WorkspaceStorageCache cache, String id)
   {
      NodeData cached = (NodeData)cache.get(id);
      assertNotNull("Node " + id + " is not in the cache", cached);
      return cached.getACL();
   }

   /**
    * Creates a child of the given node, with a child of its own inheriting its ACL, and registers their ACL before
    * the change and the expected one after it.
    */
   private void addAclNode(NodeData parent, String id, InternalQName[] mixins, AccessControlList acl,
      AccessControlList expectedAcl, int order, boolean withChild, List<NodeData> childs,
      Map<NodeData, NodeData> grandChilds, Map<String, AccessControlList> before,
      Map<String, AccessControlList> expected)
   {
      NodeData child =
         new PersistedNodeData(id, QPath.makeChildPath(parent.getQPath(), new InternalQName(null, id)),
            parent.getIdentifier(), 1, order, Constants.NT_UNSTRUCTURED, mixins, acl);
      childs.add(child);
      before.put(id, acl);
      expected.put(id, expectedAcl);
      if (withChild)
      {
         NodeData grandChild =
            new PersistedNodeData(id + "Child", QPath.makeChildPath(child.getQPath(), new InternalQName(null, id
               + "Child")), id, 1, 0, Constants.NT_UNSTRUCTURED, new InternalQName[0], acl);
         grandChilds.put(child, grandChild);
         before.put(grandChild.getIdentifier(), acl);
         expected.put(grandChild.getIdentifier(), expectedAcl);
      }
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