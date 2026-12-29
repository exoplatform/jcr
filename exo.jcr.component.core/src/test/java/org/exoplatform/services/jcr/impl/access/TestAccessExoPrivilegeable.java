/*
 * Copyright (C) 2009 eXo Platform SAS.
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
package org.exoplatform.services.jcr.impl.access;

import org.exoplatform.services.jcr.BaseStandaloneTest;
import org.exoplatform.services.jcr.access.AccessControlEntry;
import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.core.CredentialsImpl;
import org.exoplatform.services.jcr.core.ExtendedNode;
import org.exoplatform.services.jcr.core.ExtendedSession;
import org.exoplatform.services.jcr.core.WorkspaceContainerFacade;
import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache;
import org.exoplatform.services.jcr.datamodel.ItemData;
import org.exoplatform.services.jcr.datamodel.ItemType;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.impl.backup.Backupable;
import org.exoplatform.services.jcr.impl.core.NodeImpl;
import org.exoplatform.services.jcr.impl.core.SessionImpl;
import org.exoplatform.services.jcr.impl.core.itemfilters.PatternQPathEntry;
import org.exoplatform.services.jcr.impl.core.itemfilters.PatternQPathEntryFilter;
import org.exoplatform.services.jcr.impl.core.itemfilters.QPathEntryFilter;
import org.exoplatform.services.jcr.impl.dataflow.persistent.CacheableWorkspaceDataManager;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.TesterISPNCacheWorkspaceStorageCache;
import org.exoplatform.services.jcr.impl.storage.SystemDataContainerHolder;
import org.exoplatform.services.jcr.storage.WorkspaceDataContainer;
import org.exoplatform.services.jcr.storage.WorkspaceStorageConnection;
import org.exoplatform.services.security.IdentityConstants;
import org.exoplatform.services.transaction.TransactionService;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.security.AccessControlException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import javax.jcr.AccessDeniedException;
import javax.jcr.NodeIterator;
import javax.jcr.Property;
import javax.jcr.Session;

import jakarta.transaction.Status;
import jakarta.transaction.UserTransaction;

/**
 * Created by The eXo Platform SAS.<br> Prerequisite: enable access control i.e.
 * <access-control>optional</access-control>
 * 
 * @author Gennady Azarenkov
 * @version $Id:TestAccessExoPrivilegeable.java 12535 2007-02-02 15:39:26Z peterit $
 */

public class TestAccessExoPrivilegeable extends BaseStandaloneTest
{

   private ExtendedNode accessTestRoot;

   @Override
   public void setUp() throws Exception
   {
      super.setUp();
      accessTestRoot = (ExtendedNode)session.getRootNode().addNode("accessTestRoot");
      session.save();
   }

   public String getRepositoryName()
   {
      return "db1";
   }

   /**
    * tests session.checkPermission() method
    * 
    * @throws Exception
    */
   public void testSessionCheckPermission() throws Exception
   {
      NodeImpl node = null;
      node = (NodeImpl)accessTestRoot.addNode("testSessionCheckPermission");

      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      // good style of set permission
      // 1. set for me
      // 2. set for others
      // 3. remove for any
      node.setPermission("exo", PermissionType.ALL);
      node.setPermission("john", new String[]{PermissionType.READ});
      node.removePermission("any");
      session.save();

      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      session1.checkPermission("/accessTestRoot/testSessionCheckPermission", PermissionType.READ);
      try
      {
         session1.checkPermission("/accessTestRoot/testSessionCheckPermission", PermissionType.SET_PROPERTY);
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
      }

      // check permission for exo2 - nothing allowed
      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      try
      {
         session2.checkPermission("/accessTestRoot/testSessionCheckPermission", PermissionType.READ);
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
      }
   }

   public void testSubNodePermissions() throws Exception
   {
      NodeImpl newNode = (NodeImpl)accessTestRoot.addNode("node1");
      newNode.addMixin("exo:privilegeable");
      newNode.setPermission("exo", new String[]{PermissionType.READ});
      newNode.setPermission("*:/platform/administrators", PermissionType.ALL);
      newNode.removePermission("any");
      accessTestRoot.save();

      NodeImpl subnode = (NodeImpl)newNode.addNode("subnode");
      subnode.addMixin("exo:privilegeable");
      newNode.save();

      Session session1 = repository.login(new CredentialsImpl("exo", "exo".toCharArray()));
      try
      {
         subnode = (NodeImpl)session1.getItem(subnode.getPath());

         assertEquals("User 'exo' permissions are wrong", PermissionType.READ, subnode.getACL().getPermissions("exo")
            .get(0));
         assertEquals("User 'exo' permissions are wrong", "exo " + PermissionType.READ, subnode.getProperty(
            "exo:permissions").getValues()[0].getString());
      }
      finally
      {
         session1.logout();
      }
   }

   public void testSubNodeInheritedPermissions() throws Exception
   {
      NodeImpl newNode = (NodeImpl)accessTestRoot.addNode("node1");
      newNode.addMixin("exo:privilegeable");
      newNode.setPermission("exo", new String[]{PermissionType.READ});
      newNode.setPermission("*:/platform/administrators", PermissionType.ALL);
      newNode.removePermission("any");
      accessTestRoot.save();

      NodeImpl subnode = (NodeImpl)newNode.addNode("subnode");
      subnode.addMixin("exo:owneable");
      newNode.save();

      Session session1 = repository.login(new CredentialsImpl("exo", "exo".toCharArray()));
      try
      {
         subnode = (NodeImpl)session1.getItem(subnode.getPath());
         assertEquals("User 'exo' permissions are wrong", PermissionType.READ, subnode.getACL().getPermissions("exo")
            .get(0));
      }
      finally
      {
         session1.logout();
      }
   }

   public void testGetNodeWithoutParentREAD() throws Exception
   {
      NodeImpl newNode = (NodeImpl)accessTestRoot.addNode("node1");
      newNode.addMixin("exo:privilegeable");
      newNode.setPermission("exo", new String[]{PermissionType.SET_PROPERTY});
      newNode.setPermission("*:/platform/administrators", PermissionType.ALL);
      newNode.removePermission("any");
      Property p = newNode.setProperty("property", "property");
      NodeImpl n = (NodeImpl)newNode.addNode("subnode");
      Property np = n.setProperty("property1", "property1");
      n.addMixin("exo:privilegeable");
      n.setPermission("exo", new String[]{PermissionType.READ, PermissionType.SET_PROPERTY});

      accessTestRoot.save();

      // user exo will try set property
      Session session1 = repository.login(new CredentialsImpl("exo", "exo".toCharArray()));
      NodeImpl acr = (NodeImpl)session1.getItem(accessTestRoot.getPath());
      try
      {
         acr.getNode("node1");
         fail("Node " + newNode.getPath() + " has no permissions for read by 'exo'");
      }
      catch (AccessDeniedException e)
      {
         // ok
      }

      try
      {
         assertNotNull("Node should be accessible", acr.getNode("node1/subnode"));
      }
      catch (AccessDeniedException e)
      {
         e.printStackTrace();
         fail("User 'exo' shoould be able to get the node " + n.getPath());
      }

      try
      {
         assertNotNull("Property should be accessible", acr.getProperty("node1/subnode/property1"));
      }
      catch (AccessDeniedException e)
      {
         e.printStackTrace();
         fail("User 'exo' shoould be able to get the property " + np.getPath());
      }

      try
      {
         assertNotNull("Node should be accessible", session1.getItem(n.getPath()));
      }
      catch (AccessDeniedException e)
      {
         e.printStackTrace();
         fail("User 'exo' shoould be able to get the node " + n.getPath());
      }

      try
      {
         assertNotNull("Property should be accessible", session1.getItem(np.getPath()));
      }
      catch (AccessDeniedException e)
      {
         e.printStackTrace();
         fail("User 'exo' shoould be able to get the property " + np.getPath());
      }
   }

   public void testGetPropertyWithoutParentREAD() throws Exception
   {
      NodeImpl newNode = (NodeImpl)accessTestRoot.addNode("node1");
      newNode.addMixin("exo:privilegeable");
      newNode.setPermission("exo", new String[]{PermissionType.ADD_NODE});
      newNode.setPermission("*:/platform/administrators", PermissionType.ALL);
      newNode.removePermission("any");
      Property p = newNode.setProperty("property", "property");

      accessTestRoot.save();

      // user exo will try set property
      Session session1 = repository.login(new CredentialsImpl("exo", "exo".toCharArray()));
      NodeImpl acr = (NodeImpl)session1.getItem(accessTestRoot.getPath());

      // property it's a node rights issue
      try
      {
         acr.getProperty("node1/property").getString();
         fail("User 'exo' hasn't rights to get property " + p.getPath());
      }
      catch (AccessDeniedException e)
      {
         // ok
      }
   }

   /**
    * Removing exo:privilegeable from a node whose children were read: the node and the children
    * inheriting its permission entries take the ones of its parent, the owner stays the one of the node and the
    * children with their own permission entries or owner keep them.
    */
   public void testRemoveExoPrivilegeableUpdatesACL() throws Exception
   {
      String parentPath = createACLTree("testRemoveExoPrivilegeableUpdatesACL");
      String owner = session.getUserID();
      assertACLs("before the removal", parentPath, owner, entries("mary"));

      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:privilegeable");
      assertEquals("Owner of the node not saved yet", owner, node.getACL().getOwner());
      assertEquals("Permissions of the node not saved yet", entries("john"), entries(node.getACL()));
      session.save();

      assertACLs("cached after the removal", parentPath, owner, entries("john"));
      cleanWorkspaceCache();
      assertACLs("read from the storage after the removal", parentPath, owner, entries("john"));
   }

   /**
    * Restoring a version which doesn't have exo:privilegeable: the node and its child take the permission entries of
    * the parent again.
    */
   public void testRestoreAVersionWithoutExoPrivilegeable() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testRestoreAVersionWithoutExoPrivilegeable");
      NodeImpl node = (NodeImpl)session.getItem(paths[0]);
      node.addMixin("mix:versionable");
      session.save();
      node.checkin();
      node.checkout();
      List<String> inherited = readACLs(paths);

      node.addMixin("exo:privilegeable");
      node.setPermission(session.getUserID(), PermissionType.ALL);
      node.setPermission("mary", new String[]{PermissionType.READ});
      session.save();
      List<String> own = readACLs(paths);
      assertTrue("Permissions of the node: " + own, own.get(0).contains("mary"));
      assertTrue("Permissions of the child: " + own, own.get(1).contains("mary"));

      node.restore("1", true);

      assertFalse(((NodeImpl)session.getItem(paths[0])).isNodeType("exo:privilegeable"));
      assertEquals("ACLs after the restore", inherited, readACLs(paths));
      assertCachedACLsAsStored(paths);
   }

   /**
    * Removing exo:owneable from a node whose children were read: the node and the children inheriting its owner take
    * the one of its parent, the permission entries stay the ones of the node and the children with their own
    * permission entries or owner keep them.
    */
   public void testRemoveExoOwneableUpdatesACL() throws Exception
   {
      String parentPath = createACLTree("testRemoveExoOwneableUpdatesACL");
      String parentOwner = ((NodeImpl)session.getItem(parentPath)).getACL().getOwner();
      assertFalse("The owner of the parent must differ from the one of the node", parentOwner.equals(session
         .getUserID()));
      assertACLs("before the removal", parentPath, session.getUserID(), entries("mary"));

      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:owneable");
      assertEquals("Owner of the node not saved yet", parentOwner, node.getACL().getOwner());
      assertEquals("Permissions of the node not saved yet", entries("mary"), entries(node.getACL()));
      session.save();

      assertACLs("cached after the removal", parentPath, parentOwner, entries("mary"));
      cleanWorkspaceCache();
      assertACLs("read from the storage after the removal", parentPath, parentOwner, entries("mary"));
   }

   /**
    * Removing exo:privilegeable then exo:owneable, each one saved: the node and the children inheriting from it
    * take the ACL of its parent once it has neither of them.
    */
   public void testRemoveBothMixinsInTwoSavesUpdatesACL() throws Exception
   {
      String parentPath = createACLTree("testRemoveBothMixinsInTwoSavesUpdatesACL");
      String parentOwner = ((NodeImpl)session.getItem(parentPath)).getACL().getOwner();

      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:privilegeable");
      session.save();
      assertACLs("cached after the first removal", parentPath, session.getUserID(), entries("john"));

      node.removeMixin("exo:owneable");
      session.save();
      assertACLs("cached after the second removal", parentPath, parentOwner, entries("john"));
      cleanWorkspaceCache();
      assertACLs("read from the storage after the second removal", parentPath, parentOwner, entries("john"));
   }

   /**
    * The root node has no parent: without exo:privilegeable, its permission entries are the default ones, whatever its
    * own permission entries were.
    */
   public void testRemoveExoPrivilegeableOfTheRootNode() throws Exception
   {
      NodeImpl rootNode = (NodeImpl)session.getRootNode();
      String owner = rootNode.getACL().getOwner();
      Set<String> defaultEntries = new TreeSet<String>();
      for (String permission : PermissionType.ALL)
      {
         defaultEntries.add(IdentityConstants.ANY + " " + permission);
      }
      try
      {
         // Permission entries of its own, not saved, other than the default ones
         rootNode.setPermission(session.getUserID(), PermissionType.ALL);
         rootNode.setPermission("mary", new String[]{PermissionType.READ});
         rootNode.removePermission(IdentityConstants.ANY);
         Set<String> ownEntries = entries("mary");
         assertEquals("Permissions of the root node before the removal", ownEntries, entries(rootNode.getACL()));
         assertFalse("The permission entries of the root node must differ from the default ones", defaultEntries
            .equals(ownEntries));

         rootNode.removeMixin("exo:privilegeable");

         assertEquals("Owner of the root node", owner, rootNode.getACL().getOwner());
         assertEquals("Permissions of the root node", defaultEntries, entries(rootNode.getACL()));
      }
      finally
      {
         session.refresh(false);
      }
   }

   /**
    * The rights on the node are checked before the removal of exo:privilegeable from a saved node, not from a node
    * that is not saved yet: whatever the permission entries of a new node are, the removal of the mixin type goes
    * through.
    */
   public void testRemoveExoPrivilegeableFromANewNode() throws Exception
   {
      try
      {
         NodeImpl node = (NodeImpl)accessTestRoot.addNode("testRemoveExoPrivilegeableFromANewNode");
         node.addMixin("exo:privilegeable");
         node.setPermission(session.getUserID(), PermissionType.ALL);
         node.removePermission(IdentityConstants.ANY);
         node.setPermission(session.getUserID(), new String[]{PermissionType.READ});
         assertFalse("The session user must not own the node", session.getUserID().equals(node.getACL().getOwner()));
         try
         {
            node.checkPermission(PermissionType.SET_PROPERTY);
            fail("The permission entries of the node must not give the right to set a property");
         }
         catch (AccessControlException e)
         {
            // the rights of the node are the ones checked on a saved node
         }

         node.removeMixin("exo:privilegeable");

         assertFalse("exo:privilegeable is removed from the new node", node.isNodeType("exo:privilegeable"));
      }
      finally
      {
         session.refresh(false);
      }
   }

   /**
    * A user with every right on the parent of a node whose own permission entries give him the read right only cannot
    * remove exo:privilegeable from the node: the rights are needed on the node before the removal (when removing the
    * mixin type) and on the ACL it gets after the removal (when saving).
    */
   public void testRemoveExoPrivilegeableNeedsRightsOnTheNode() throws Exception
   {
      String nodePath =
         createNodeBelowParentOfJohn("testRemoveExoPrivilegeableNeedsRightsOnTheNode", false,
            new String[]{PermissionType.READ});

      assertRemoveMixinRefused("exo:privilegeable", nodePath);
   }

   /**
    * A user owning the parent of a node whose owner is someone else and whose own permission entries give him the read
    * right only cannot remove exo:owneable from the node: the rights are needed on the node before the removal (when
    * removing the mixin type) and on the ACL it gets after the removal (when saving).
    */
   public void testRemoveExoOwneableNeedsRightsOnTheNode() throws Exception
   {
      String nodePath =
         createNodeBelowParentOfJohn("testRemoveExoOwneableNeedsRightsOnTheNode", true,
            new String[]{PermissionType.READ});
      Session johnSession = repository.login(new CredentialsImpl("john", "exo".toCharArray()), "ws");
      try
      {
         String parentPath = accessTestRoot.getPath() + "/testRemoveExoOwneableNeedsRightsOnTheNode";
         ((NodeImpl)johnSession.getItem(parentPath)).addMixin("exo:owneable");
         johnSession.save();
         assertEquals("Owner of the parent", "john", ((NodeImpl)johnSession.getItem(parentPath)).getACL().getOwner());
      }
      finally
      {
         johnSession.logout();
      }

      assertRemoveMixinRefused("exo:owneable", nodePath);
   }

   /**
    * A user with every right on a node through its own permission entries and the read right only on its parent can
    * remove exo:privilegeable from the node, but cannot save the removal: the rights are also needed on the ACL the
    * node gets after the removal, the one of its parent.
    */
   public void testRemoveExoPrivilegeableNeedsRightsAfterTheRemoval() throws Exception
   {
      String nodePath =
         createNodeBelowParentOfJohn("testRemoveExoPrivilegeableNeedsRightsAfterTheRemoval", false,
            new String[]{PermissionType.READ}, PermissionType.ALL);

      Session johnSession = repository.login(new CredentialsImpl("john", "exo".toCharArray()), "ws");
      try
      {
         NodeImpl node = (NodeImpl)johnSession.getItem(nodePath);
         // the rights of the node before the removal are enough to remove the mixin type
         node.removeMixin("exo:privilegeable");
         try
         {
            johnSession.save();
            fail("john is not allowed to save the removal of exo:privilegeable from " + nodePath);
         }
         catch (AccessDeniedException e)
         {
            // refused when saving, the rights of the parent are the ones the node gets
         }
      }
      finally
      {
         johnSession.logout();
      }

      assertNodeHasMixin("exo:privilegeable", nodePath);
   }

   /**
    * Removing exo:privilegeable needs both the right to set a property and the right to remove one on the node: a user
    * with every right on its parent and one of them only on the node is refused.
    */
   public void testRemoveExoPrivilegeableNeedsSetPropertyAndRemoveOnTheNode() throws Exception
   {
      String nodePath =
         createNodeBelowParentOfJohn("testRemoveExoPrivilegeableNeedsSetProperty", false, new String[]{
            PermissionType.READ, PermissionType.SET_PROPERTY});
      assertRemoveMixinRefused("exo:privilegeable", nodePath);

      nodePath =
         createNodeBelowParentOfJohn("testRemoveExoPrivilegeableNeedsRemove", false, new String[]{
            PermissionType.READ, PermissionType.REMOVE});
      assertRemoveMixinRefused("exo:privilegeable", nodePath);
   }

   /**
    * A user with every right on a node, who is not its owner, removes exo:privilegeable from it.
    */
   public void testRemoveExoPrivilegeableWithRightsOnTheNode() throws Exception
   {
      String nodePath = createNodeBelowParentOfJohn("testRemoveExoPrivilegeableWithRightsOnTheNode", false, null);

      Session johnSession = repository.login(new CredentialsImpl("john", "exo".toCharArray()), "ws");
      try
      {
         ((NodeImpl)johnSession.getItem(nodePath)).removeMixin("exo:privilegeable");
         johnSession.save();
      }
      finally
      {
         johnSession.logout();
      }

      Session reader = repository.login(credentials, "ws");
      try
      {
         NodeImpl node = (NodeImpl)reader.getItem(nodePath);
         assertFalse("exo:privilegeable is removed", node.isNodeType("exo:privilegeable"));
         Set<String> parentEntries = new TreeSet<String>();
         for (String permission : PermissionType.ALL)
         {
            parentEntries.add(session.getUserID() + " " + permission);
            parentEntries.add("john " + permission);
         }
         assertEquals("Permissions of the node", parentEntries, entries(node.getACL()));
      }
      finally
      {
         reader.logout();
      }
   }

   /**
    * The list of the parent changed in the same session after the removal, and saved with it.
    */
   public void testParentChangedAfterTheRemovalAndSavedWithIt() throws Exception
   {
      String parentPath = createACLTree("testParentChangedAfterTheRemovalAndSavedWithIt");
      String[] paths = treePaths(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      ((NodeImpl)session.getItem(parentPath)).setPermission("bob", new String[]{PermissionType.READ});
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * The same with a node that is exo:owneable only: the update of the children of the parent, applied after the
    * removal, does not bring back the node as it was.
    */
   public void testParentChangedAfterTheRemovalOfTheOnlyACLMixin() throws Exception
   {
      NodeImpl parent = (NodeImpl)accessTestRoot.addNode("testParentChangedAfterTheRemovalOfTheOnlyACLMixin");
      parent.addMixin("exo:privilegeable");
      parent.setPermission(session.getUserID(), PermissionType.ALL);
      parent.removePermission(IdentityConstants.ANY);
      NodeImpl node = (NodeImpl)parent.addNode("node");
      node.addMixin("exo:owneable");
      node.addNode("child");
      session.save();
      String[] paths = {node.getPath(), node.getPath() + "/child"};
      readACLs(paths);

      node.removeMixin("exo:owneable");
      parent.setPermission("bob", new String[]{PermissionType.READ});
      session.save();

      Session reader = repository.login(credentials, "ws");
      try
      {
         assertFalse("exo:owneable is removed", ((NodeImpl)reader.getItem(paths[0])).isNodeType("exo:owneable"));
      }
      finally
      {
         reader.logout();
      }
      assertCachedACLsAsStored(paths);
   }

   /**
    * The list of the parent changed before the removal, and only the node saved.
    */
   public void testParentChangedButNotSaved() throws Exception
   {
      String parentPath = createACLTree("testParentChangedButNotSaved");
      String[] paths = treePaths(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath)).setPermission("bob", new String[]{PermissionType.READ});
      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:privilegeable");
      node.save();
      session.refresh(false);

      assertCachedACLsAsStored(paths);
   }

   /**
    * The list of the parent saved by another session between the removal and the save.
    */
   public void testParentSavedByAnotherSessionBeforeTheSave() throws Exception
   {
      String parentPath = createACLTree("testParentSavedByAnotherSessionBeforeTheSave");
      String[] paths = treePaths(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      addReaderInAnotherSession(parentPath, "bob");
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * A child added below the node after the removal takes its ACL from the session, not from the stored parent.
    */
   public void testChildAddedAfterTheRemoval() throws Exception
   {
      String parentPath = createACLTree("testChildAddedAfterTheRemoval");
      readACLs(treePaths(parentPath));

      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:privilegeable");
      node.addNode("added");
      addReaderInAnotherSession(parentPath, "bob");
      session.save();

      assertCachedACLsAsStored(parentPath + "/node", parentPath + "/node/added");
   }

   /**
    * A mixin type that does not change the ACL keeps the node and its children in the cache.
    */
   public void testUnrelatedMixinKeepsTheCacheEntries() throws Exception
   {
      String parentPath = createACLTree("testUnrelatedMixinKeepsTheCacheEntries");
      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      String nodeId = node.getInternalIdentifier();
      String childId = ((NodeImpl)session.getItem(parentPath + "/node/child")).getInternalIdentifier();
      readACLs(treePaths(parentPath));

      node.addMixin("mix:referenceable");
      session.save();

      assertNotNull("The node is still cached", workspaceCache().get(nodeId));
      assertNotNull("Its child is still cached", workspaceCache().get(childId));
   }

   /**
    * A new node, which lacks both mixin types of the ACL, is cached with the mixin type added before its first save.
    */
   public void testNewNodeWithAMixinIsCached() throws Exception
   {
      NodeImpl node = (NodeImpl)accessTestRoot.addNode("testNewNodeWithAMixinIsCached");
      node.addMixin("mix:referenceable");
      String nodeId = node.getInternalIdentifier();
      session.save();

      assertNotNull("The node is cached", workspaceCache().get(nodeId));
   }

   /**
    * The children read, after the save, through a node object another session holds from before it.
    */
   public void testChildrenReadThroughANodeHeldFromBeforeTheSave() throws Exception
   {
      String parentPath = createACLTree("testChildrenReadThroughANodeHeldFromBeforeTheSave");
      String[] paths = treePaths(parentPath);
      Session other = repository.login(credentials, "ws");
      try
      {
         NodeImpl held = (NodeImpl)other.getItem(parentPath + "/node");
         NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
         String nodeId = node.getInternalIdentifier();
         String childId = ((NodeImpl)session.getItem(parentPath + "/node/child")).getInternalIdentifier();
         readACLs(paths);

         node.removeMixin("exo:privilegeable");
         session.save();
         TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(workspaceCache());

         assertNull("The node is no longer cached", workspaceCache().get(nodeId));
         assertNull("Its child is no longer cached", workspaceCache().get(childId));
         for (NodeIterator childs = held.getNodes(); childs.hasNext();)
         {
            childs.nextNode();
         }
      }
      finally
      {
         other.logout();
      }

      assertCachedACLsAsStored(paths);
   }

   /**
    * The list of the parent changed and not saved, then the removal, the save of the node and its children read in
    * the same session.
    */
   public void testChildrenReadInTheSameSessionAfterTheNodeSave() throws Exception
   {
      String parentPath = createACLTree("testChildrenReadInTheSameSessionAfterTheNodeSave");
      String[] paths = treePaths(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath)).setPermission("bob", new String[]{PermissionType.READ});
      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      node.removeMixin("exo:privilegeable");
      node.save();
      for (NodeIterator childs = node.getNodes(); childs.hasNext();)
      {
         childs.nextNode();
      }
      session.refresh(false);

      assertCachedACLsAsStored(paths);
   }

   /**
    * The node read by its identifier after the save, the list of its parent being saved earlier.
    */
   public void testNodeReadByIdentifierAfterTheSave() throws Exception
   {
      String parentPath = createACLTree("testNodeReadByIdentifierAfterTheSave");
      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      String nodeId = node.getInternalIdentifier();

      node.removeMixin("exo:privilegeable");
      session.save();

      Session reader = repository.login(credentials, "ws");
      try
      {
         reader.getItem(parentPath);
         NodeImpl read = (NodeImpl)((SessionImpl)reader).getNodeByIdentifier(nodeId);
         assertEquals("Permissions of the node", entries("john"), entries(read.getACL()));
      }
      finally
      {
         reader.logout();
      }
   }

   /**
    * A node moved below the node, from outside of it, in the same save as the removal.
    */
   public void testNodeMovedBelowAfterTheRemoval() throws Exception
   {
      String parentPath = createACLTree("testNodeMovedBelowAfterTheRemoval");
      ((NodeImpl)session.getItem(parentPath)).addNode("outside");
      session.save();
      readACLs(treePaths(parentPath));

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      session.move(parentPath + "/outside", parentPath + "/node/moved");
      addReaderInAnotherSession(parentPath, "bob");
      session.save();

      assertCachedACLsAsStored(parentPath + "/node", parentPath + "/node/moved");
   }

   /**
    * The cache does not hold the node when the removal is saved, and holds a child of it.
    */
   public void testRemovalOfANodeUnknownToTheCache() throws Exception
   {
      String parentPath = createACLTree("testRemovalOfANodeUnknownToTheCache");
      String[] paths = treePaths(parentPath);
      NodeImpl node = (NodeImpl)session.getItem(parentPath + "/node");
      readACLs(paths);

      node.removeMixin("exo:privilegeable");
      removeFromCache(node.getInternalIdentifier());
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * The cache does not hold the parent of the node when the removal is saved.
    */
   public void testRemovalBelowAParentUnknownToTheCache() throws Exception
   {
      String parentPath = createACLTree("testRemovalBelowAParentUnknownToTheCache");
      String[] paths = treePaths(parentPath);
      NodeImpl parent = (NodeImpl)session.getItem(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      addReaderInAnotherSession(parentPath, "bob");
      cacheAgain(paths);
      removeFromCache(parent.getInternalIdentifier());
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * A new node is saved with exo:privilegeable then loses it in the same transaction, in which another session changes
    * its parent before the second save.
    */
   public void testNewNodeGainingThenLosingAMixinInOneTransaction() throws Exception
   {
      String parentPath = createACLTree("testNewNodeGainingThenLosingAMixin");

      NodeImpl node = (NodeImpl)((NodeImpl)session.getItem(parentPath)).addNode("new");
      node.addMixin("exo:privilegeable");
      inOneTransaction(() -> {
         session.save();
         node.removeMixin("exo:privilegeable");
         addReaderInAnotherSession(parentPath, "bob");
         session.save();
      });

      assertCachedACLsAsStored(parentPath + "/new");
   }

   /**
    * Two levels of nodes inheriting from the node.
    */
   public void testRemovalAboveTwoLevelsOfChildren() throws Exception
   {
      String parentPath = createACLTree("testRemovalAboveTwoLevelsOfChildren");
      ((NodeImpl)session.getItem(parentPath + "/node/child")).addNode("grandChild");
      session.save();
      String[] paths = {parentPath + "/node/child", parentPath + "/node/child/grandChild"};
      readACLs(paths);

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      addReaderInAnotherSession(parentPath, "bob");
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * A child of the node deleted in the same save as the removal is not put back in the cache.
    */
   public void testChildDeletedInTheSameSave() throws Exception
   {
      String parentPath = createACLTree("testChildDeletedInTheSameSave");
      String childId = ((NodeImpl)session.getItem(parentPath + "/node/child")).getInternalIdentifier();
      readACLs(treePaths(parentPath));

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      session.getItem(parentPath + "/node/child").remove();
      session.save();

      assertNull("The deleted child is not cached", workspaceCache().get(childId));
   }

   /**
    * A child moved out of the node in the same save as the removal, below a node with its own permission entries.
    */
   public void testChildMovedAwayInTheSameSave() throws Exception
   {
      String parentPath = createACLTree("testChildMovedAwayInTheSameSave");
      NodeImpl other = (NodeImpl)((NodeImpl)session.getItem(parentPath)).addNode("other");
      other.addMixin("exo:privilegeable");
      other.setPermission("bob", new String[]{PermissionType.READ});
      session.save();
      readACLs(treePaths(parentPath));

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      session.move(parentPath + "/node/child", parentPath + "/other/moved");
      session.save();

      assertCachedACLsAsStored(parentPath + "/other/moved");
   }

   /**
    * A subtree moved within the node, its descendants not being listed by the move, in the same save as the removal.
    */
   public void testSubtreeMovedWithoutItsDescendantsInTheSameSave() throws Exception
   {
      String parentPath = createACLTree("testSubtreeMovedWithoutItsDescendantsInTheSameSave");
      NodeImpl grandChild = (NodeImpl)((NodeImpl)session.getItem(parentPath + "/node/child")).addNode("grandChild");
      String grandChildId = grandChild.getInternalIdentifier();
      session.save();
      readACLs(parentPath + "/node/child", parentPath + "/node/child/grandChild");

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      ((ExtendedSession)session).move(parentPath + "/node/child", parentPath + "/node/movedChild", false);
      session.save();

      Session reader = repository.login(credentials, "ws");
      try
      {
         NodeImpl read = (NodeImpl)((SessionImpl)reader).getNodeByIdentifier(grandChildId);
         assertEquals("Path of the grand child", parentPath + "/node/movedChild/grandChild", read.getPath());
      }
      finally
      {
         reader.logout();
      }
      assertCachedACLsAsStored(parentPath + "/node/movedChild/grandChild");
   }

   /**
    * A node with a cached child gains then loses exo:owneable, saved twice in one transaction.
    */
   public void testExistingNodeGainingThenLosingExoOwneableInOneTransaction() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testExistingNodeGainingThenLosingExoOwneableInOneTransaction");

      NodeImpl node = (NodeImpl)session.getItem(paths[0]);
      inOneTransaction(() -> {
         node.addMixin("exo:owneable");
         session.save();
         node.removeMixin("exo:owneable");
         session.save();
      });

      assertCachedACLsAsStored(paths);
   }

   /**
    * A node with a cached child gains exo:privilegeable and a permission then loses the mixin type, saved twice in one
    * transaction.
    */
   public void testExistingNodeGainingThenLosingExoPrivilegeableInOneTransaction() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testExistingNodeGainingThenLosingExoPrivilegeableInOneTransaction");

      NodeImpl node = (NodeImpl)session.getItem(paths[0]);
      inOneTransaction(() -> {
         node.addMixin("exo:privilegeable");
         node.setPermission("mary", new String[]{PermissionType.READ});
         session.save();
         node.removeMixin("exo:privilegeable");
         session.save();
      });

      assertCachedACLsAsStored(paths);
   }

   /**
    * The mixin type is removed from a child of the node, then from the node, and the cache does not hold their parent.
    */
   public void testRemovalFromAChildThenItsParent() throws Exception
   {
      String parentPath = createACLTree("testRemovalFromAChildThenItsParent");
      String[] paths = {parentPath + "/node", parentPath + "/node/entriesChild"};
      ((NodeImpl)session.getItem(paths[1])).addMixin("exo:owneable");
      session.save();
      NodeImpl parent = (NodeImpl)session.getItem(parentPath);
      readACLs(paths);

      ((NodeImpl)session.getItem(paths[1])).removeMixin("exo:privilegeable");
      ((NodeImpl)session.getItem(paths[0])).removeMixin("exo:privilegeable");
      addReaderInAnotherSession(parentPath, "bob");
      cacheAgain(paths);
      removeFromCache(parent.getInternalIdentifier());
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * A node is moved below a child of the node, then that child, unknown to the cache, gets an unrelated mixin type.
    */
   public void testNodeMovedBelowAChildChangedLater() throws Exception
   {
      String parentPath = createACLTree("testNodeMovedBelowAChildChangedLater");
      ((NodeImpl)session.getItem(parentPath)).addNode("outside");
      session.save();
      NodeImpl child = (NodeImpl)session.getItem(parentPath + "/node/child");
      readACLs(treePaths(parentPath));

      ((NodeImpl)session.getItem(parentPath + "/node")).removeMixin("exo:privilegeable");
      session.move(parentPath + "/outside", parentPath + "/node/child/moved");
      child.addMixin("mix:referenceable");
      removeFromCache(child.getInternalIdentifier());
      session.save();

      assertCachedACLsAsStored(parentPath + "/node/child", parentPath + "/node/child/moved");
   }

   /**
    * The children listed through a node object of a session have the ACL of the parent the workspace shares, whatever
    * the session holds.
    */
   public void testACLOfListedChildrenComesFromTheSharedParent() throws Exception
   {
      assertACLsAfterUseOfAHeldNode("testACLOfListedChildrenComesFromTheSharedParent", held -> {
         removeFromCache(((NodeImpl)held.getNode("child")).getInternalIdentifier());
         assertEquals("Children", 1, count(held.getNodes()));
      });
   }

   /**
    * The same with the children listed by page.
    */
   public void testACLOfChildrenListedByPageComesFromTheSharedParent() throws Exception
   {
      assertACLsAfterUseOfAHeldNode("testACLOfChildrenListedByPageComesFromTheSharedParent", held -> {
         removeFromCache(((NodeImpl)held.getNode("child")).getInternalIdentifier());
         assertEquals("Children", 1, count(held.getNodesLazily(10)));
      });
   }

   /**
    * The same with the children listed by name pattern.
    */
   public void testACLOfChildrenListedByPatternComesFromTheSharedParent() throws Exception
   {
      assertACLsAfterUseOfAHeldNode("testACLOfChildrenListedByPatternComesFromTheSharedParent", held -> {
         removeFromCache(((NodeImpl)held.getNode("child")).getInternalIdentifier());
         assertEquals("Children", 1, count(held.getNodes("chil*")));
      });
   }

   /**
    * The same with a child read by its name.
    */
   public void testACLOfAChildReadByNameComesFromTheSharedParent() throws Exception
   {
      assertACLsAfterUseOfAHeldNode("testACLOfAChildReadByNameComesFromTheSharedParent", held -> {
         String childId = ((NodeImpl)held.getNode("child")).getInternalIdentifier();
         removeFromCache(childId);
         held.getNode("child");
         assertNotNull("The child is cached", workspaceCache().get(childId));
      });
   }

   /**
    * A node added below a node object of a session is cached with the ACL of the parent the workspace shares.
    */
   public void testACLOfAnAddedNodeComesFromTheSharedParent() throws Exception
   {
      String name = "testACLOfAnAddedNodeComesFromTheSharedParent";
      assertACLsAfterUseOfAHeldNode(name, held -> {
         String addedId = ((NodeImpl)held.addNode("added")).getInternalIdentifier();
         held.getSession().save();
         assertNotNull("The added node is cached", workspaceCache().get(addedId));
      }, accessTestRoot.getPath() + "/" + name + "/node/added");
   }

   /**
    * A mixin type added through a node object of a session keeps, for the node and its cached children, the ACL of the
    * parent the workspace shares.
    */
   public void testACLOfANodeWithANewMixinComesFromTheSharedParent() throws Exception
   {
      assertACLsAfterUseOfAHeldNode("testACLOfANodeWithANewMixinComesFromTheSharedParent", held -> {
         String childId = ((NodeImpl)held.getNode("child")).getInternalIdentifier();
         held.addMixin("mix:referenceable");
         held.getSession().save();
         assertNotNull("The node is cached", workspaceCache().get(held.getInternalIdentifier()));
         assertNotNull("Its child is cached", workspaceCache().get(childId));
      });
   }

   /**
    * A mixin type added through a node object of a session leaves to the node the permission entries of its own the
    * workspace shares, and to the nodes inheriting from it.
    */
   public void testOwnEntriesAfterANewMixin() throws Exception
   {
      assertOwnEntriesAfterASaveOfAHeldNode("testOwnEntriesAfterANewMixin", false, this::addMixinAndSave);
   }

   /**
    * The same with a node which has its own owner too, and inherits nothing.
    */
   public void testOwnEntriesOfAnOwneableNodeAfterANewMixin() throws Exception
   {
      assertOwnEntriesAfterASaveOfAHeldNode("testOwnEntriesOfAnOwneableNodeAfterANewMixin", true,
         this::addMixinAndSave);
   }

   /**
    * The same with a move of the node, saved after another change of its entries.
    */
   public void testOwnEntriesAfterAMove() throws Exception
   {
      assertOwnEntriesAfterASaveOfAHeldNode("testOwnEntriesAfterAMove", false, held -> {
         String path = held.getPath();
         held.getSession().move(path, path + "Moved");
         addReaderInAnotherSession(path, "mary");
         cacheAgain(path);
         held.getSession().save();
      });
   }

   /**
    * With a parent the cache holds, a list of children or a child read by name is one read of the storage. The parent
    * is read from the storage, once, when the cache does not hold it.
    */
   public void testStorageReadsOfChildren() throws Exception
   {
      createPlainNodeWithChild("testStorageReadsOfChildren");
      NodeImpl node = (NodeImpl)session.getItem(accessTestRoot.getPath() + "/testStorageReadsOfChildren/node");
      String childId = ((NodeImpl)node.getNode("child")).getInternalIdentifier();
      NodeData nodeData = (NodeData)workspaceCache().get(node.getInternalIdentifier());
      QPathEntry childName = new QPathEntry("", "child", 1);
      List<QPathEntryFilter> pattern =
         Collections.singletonList(new PatternQPathEntryFilter(new PatternQPathEntry("", "chil*", -1)));

      List<String> reads = new ArrayList<String>();
      WorkspaceContainerFacade wsc = repository.getWorkspaceContainer("ws");
      WorkspaceDataContainer storage =
         recordReads(WorkspaceDataContainer.class,
            (WorkspaceDataContainer)wsc.getComponent(WorkspaceDataContainer.class), reads);
      CacheableWorkspaceDataManager manager =
         new CacheableWorkspaceDataManager((WorkspaceEntry)wsc.getComponent(WorkspaceEntry.class), storage,
            workspaceCache(), new SystemDataContainerHolder(storage));

      List<NodeData> page = new ArrayList<NodeData>();
      manager.getChildNodesDataByPage(nodeData, 0, 0, 10, page);
      assertEquals("Children by page", 1, page.size());
      assertEquals("Reads by page", Arrays.asList("getChildNodesDataByPage"), reads);
      reads.clear();
      assertEquals("Children by pattern", 1, manager.getChildNodesData(nodeData, pattern).size());
      assertEquals("Reads by pattern", Arrays.asList("getChildNodesData"), reads);
      reads.clear();
      removeFromCache(childId);
      assertNotNull("Child by name", manager.getItemData(nodeData, childName, ItemType.NODE));
      assertEquals("Reads by name", Arrays.asList("getItemData"), reads);
      reads.clear();
      assertEquals("Children", 1, manager.getChildNodesData(nodeData).size());
      assertEquals("Reads of the children", Arrays.asList("getChildNodesData"), reads);
      reads.clear();
      assertEquals("Children", 1, manager.getChildNodesData(nodeData).size());
      assertEquals("Reads of the cached children", Collections.emptyList(), reads);

      removeFromCache(childId);
      removeFromCache(nodeData.getIdentifier());
      assertEquals("Children", 1, manager.getChildNodesData(nodeData).size());
      assertEquals("Reads without the parent", Arrays.asList("getItemData by identifier", "getChildNodesData"), reads);
   }

   /**
    * The cache does not hold a node whose permission entries change, and holds the ones below it.
    */
   public void testNodesBelowAChangedNodeUnknownToTheCache() throws Exception
   {
      assertACLsBelowAChangedNode("testNodesBelowAChangedNodeUnknownToTheCache", true, false);
   }

   /**
    * The cache does not hold a node between the one whose permission entries change and a node it holds.
    */
   public void testNodesBelowANodeUnknownToTheCache() throws Exception
   {
      assertACLsBelowAChangedNode("testNodesBelowANodeUnknownToTheCache", false, true);
   }

   /**
    * The cache holds none of both.
    */
   public void testNodesBelowTwoNodesUnknownToTheCache() throws Exception
   {
      assertACLsBelowAChangedNode("testNodesBelowTwoNodesUnknownToTheCache", true, true);
   }

   private void assertACLsBelowAChangedNode(String name, boolean changedUnknown, boolean nodeUnknown) throws Exception
   {
      String[] paths = createPlainNodeWithChild(name);
      NodeImpl node = (NodeImpl)session.getItem(paths[0]);
      NodeImpl changed = node.getParent();
      String childId = ((NodeImpl)session.getItem(paths[1])).getInternalIdentifier();
      changed.setPermission("bob", new String[]{PermissionType.READ});
      if (changedUnknown)
      {
         removeFromCache(changed.getInternalIdentifier());
      }
      if (nodeUnknown)
      {
         removeFromCache(node.getInternalIdentifier());
      }
      assertNotNull("The child is cached", workspaceCache().get(childId));
      session.save();

      assertCachedACLsAsStored(paths);
   }

   /**
    * The permission entries of a node changed in a user transaction.
    */
   public void testNodesBelowANodeChangedInATransaction() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testNodesBelowANodeChangedInATransaction");
      String parentPath = ((NodeImpl)session.getItem(paths[0])).getParent().getPath();
      inOneTransaction(() -> addReaderInAnotherSession(parentPath, "bob"));

      assertCachedACLsAsStored(paths);
      cacheAgain(paths);
      assertNotNull("The node is cached again", workspaceCache().get(((NodeImpl)session.getItem(paths[0]))
         .getInternalIdentifier()));
   }

   /**
    * A node moved below another parent just after a change of the permission entries of its former parent.
    */
   public void testNodeMovedAfterAChangeOfItsParent() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testNodeMovedAfterAChangeOfItsParent");
      String target = createPlainNodeWithChild("testNodeMovedAfterAChangeOfItsParentTarget")[0];
      addReaderInAnotherSession(((NodeImpl)session.getItem(paths[0])).getParent().getPath(), "bob");
      session.move(paths[0], target + "/moved");
      session.save();

      assertCachedACLsAsStored(target + "/moved", target + "/moved/child");
   }

   /**
    * A node moved the same way, with a child the move does not list.
    */
   public void testChildOfANodeMovedAfterAChangeOfItsParent() throws Exception
   {
      String[] paths = createPlainNodeWithChild("testChildOfANodeMovedAfterAChangeOfItsParent");
      String target = createPlainNodeWithChild("testChildOfANodeMovedAfterAChangeOfItsParentTarget")[0];
      String childId = ((NodeImpl)session.getItem(paths[1])).getInternalIdentifier();
      addReaderInAnotherSession(((NodeImpl)session.getItem(target)).getParent().getPath(), "john");
      cacheAgain(target, paths[0], paths[1]);
      assertNotNull("The child is cached", workspaceCache().get(childId));

      addReaderInAnotherSession(((NodeImpl)session.getItem(paths[0])).getParent().getPath(), "bob");
      ((ExtendedSession)session).move(paths[0], target + "/moved", false);
      session.save();

      Session reader = repository.login(credentials, "ws");
      try
      {
         NodeImpl child = (NodeImpl)((SessionImpl)reader).getNodeByIdentifier(childId);
         assertEquals("Path of the child", target + "/moved/child", child.getPath());
         assertEquals("ACL of the child", readACLs(target), Arrays.asList(target + " owner " + child.getACL().getOwner()
            + " " + entries(child.getACL())));
      }
      finally
      {
         reader.logout();
      }
      assertCachedACLsAsStored(target + "/moved", target + "/moved/child");
   }

   /**
    * A node whose permission entries change, or a node above it, moved in the same save with a move that does not list
    * the nodes below, before or after the change.
    */
   public void testNodeChangedAndMovedInOneSave() throws Exception
   {
      for (boolean above : new boolean[]{false, true})
      {
         for (boolean moveFirst : new boolean[]{false, true})
         {
            for (boolean readAgain : new boolean[]{false, true})
            {
               String name = "testNodeChangedAndMovedInOneSave" + above + moveFirst + readAgain;
               NodeImpl top = (NodeImpl)accessTestRoot.addNode(name);
               session.save();
               NodeImpl changed = (NodeImpl)top.addNode("changed");
               changed.addMixin("exo:privilegeable");
               changed.addNode("node").addNode("child");
               session.save();
               if (readAgain)
               {
                  cleanWorkspaceCache();
                  readACLs(changed.getPath() + "/node", changed.getPath() + "/node/child");
               }
               String childId = ((NodeImpl)changed.getNode("node/child")).getInternalIdentifier();
               assertNotNull("The child is cached", workspaceCache().get(childId));

               String source = above ? top.getPath() : changed.getPath();
               String target = accessTestRoot.getPath() + "/" + name + "Moved";
               String targetOfChanged = above ? target + "/changed" : target;
               if (moveFirst)
               {
                  ((ExtendedSession)session).move(source, target, false);
                  ((NodeImpl)session.getItem(targetOfChanged)).setPermission("bob", new String[]{PermissionType.READ});
               }
               else
               {
                  changed.setPermission("bob", new String[]{PermissionType.READ});
                  ((ExtendedSession)session).move(source, target, false);
               }
               session.save();
               assertCachedACLAsStored(name, new String[]{childId}, new String[]{targetOfChanged + "/node/child"}, "bob");
            }
         }
      }
   }

   /**
    * The second of two same-name siblings changes in the save that removes the first one, and takes its index.
    */
   public void testSiblingChangedAndReindexedInOneSave() throws Exception
   {
      NodeImpl parent = (NodeImpl)accessTestRoot.addNode("testSiblingChangedAndReindexedInOneSave");
      parent.addNode("item");
      NodeImpl second = (NodeImpl)parent.addNode("item");
      second.addMixin("exo:privilegeable");
      second.addNode("child");
      session.save();
      String childId = ((NodeImpl)second.getNode("child")).getInternalIdentifier();
      cleanWorkspaceCache();
      readACLs(parent.getPath() + "/item[2]/child");
      assertNotNull("The child is cached", workspaceCache().get(childId));

      second.setPermission("bob", new String[]{PermissionType.READ});
      parent.getNode("item").remove();
      session.save();
      assertCachedACLAsStored("After the removal", new String[]{childId}, new String[]{parent.getPath() + "/item/child"},
         "bob");
   }

   /**
    * Checks that the cache gives nodes, all read by their identifier before any other read, at their path and with the
    * permission entries of the storage, which hold the given identity.
    */
   private void assertCachedACLAsStored(String message, String[] ids, String[] paths, String identity) throws Exception
   {
      Session reader = repository.login(credentials, "ws");
      try
      {
         for (int i = 0; i < ids.length; i++)
         {
            NodeImpl node = (NodeImpl)((SessionImpl)reader).getNodeByIdentifier(ids[i]);
            assertEquals(message + ", path", paths[i], node.getPath());
            Set<String> entries = entries(node.getACL());
            assertTrue(message + ", entries of " + paths[i] + " " + entries, entries.stream().anyMatch(entry -> entry
               .startsWith(identity + " ")));
         }
      }
      finally
      {
         reader.logout();
      }
      assertCachedACLsAsStored(paths);
   }

   private interface UseOfANode
   {
      void run(NodeImpl held) throws Exception;
   }

   /**
    * Has a session hold a node that inherits its ACL, changes the ACL of the parent of this node in another session,
    * then checks that the use of the held node leaves in the cache the ACLs of the storage.
    *
    * @param otherPaths the paths to check with the ones of the node and of its child
    */
   private void assertACLsAfterUseOfAHeldNode(String name, UseOfANode use, String... otherPaths) throws Exception
   {
      List<String> paths = new ArrayList<String>(Arrays.asList(createPlainNodeWithChild(name)));
      Session other = repository.login(credentials, "ws");
      try
      {
         NodeImpl held = (NodeImpl)other.getItem(paths.get(0));
         addReaderInAnotherSession(held.getParent().getPath(), "bob");
         cacheAgain(paths.toArray(new String[0]));
         use.run(held);
      }
      finally
      {
         other.logout();
      }
      paths.addAll(Arrays.asList(otherPaths));
      assertCachedACLsAsStored(paths.toArray(new String[0]));
   }

   private void addMixinAndSave(NodeImpl held) throws Exception
   {
      held.addMixin("mix:referenceable");
      held.getSession().save();
   }

   /**
    * Has a session hold a node that has its own permission entries, changes these entries in another session, then
    * checks that the save of the held node leaves in the cache the ACLs of the storage.
    */
   private void assertOwnEntriesAfterASaveOfAHeldNode(String name, boolean owneable, UseOfANode save) throws Exception
   {
      String path = createPlainNodeWithChild(name)[0];
      NodeImpl own = (NodeImpl)session.getItem(path).getParent();
      if (owneable)
      {
         own.addMixin("exo:owneable");
         session.save();
      }
      String savedPath;
      Session other = repository.login(credentials, "ws");
      try
      {
         NodeImpl held = (NodeImpl)other.getItem(own.getPath());
         addReaderInAnotherSession(own.getPath(), "bob");
         cacheAgain(own.getPath(), path, path + "/child");
         save.run(held);
         savedPath = held.getPath();
      }
      finally
      {
         other.logout();
      }
      assertNotNull("The node is cached", workspaceCache().get(own.getInternalIdentifier()));
      assertCachedACLsAsStored(savedPath, savedPath + "/node", savedPath + "/node/child");
   }

   private static int count(NodeIterator nodes)
   {
      int count = 0;
      for (; nodes.hasNext(); nodes.nextNode())
      {
         count++;
      }
      return count;
   }

   /**
    * Gives a storage container, or a connection of it, which keeps the names of the reads its connections send.
    */
   @SuppressWarnings("unchecked")
   private static <T> T recordReads(Class<T> type, T target, List<String> reads)
   {
      return (T)Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
         if (type == WorkspaceStorageConnection.class && method.getName().startsWith("get") && args != null)
         {
            reads.add(method.getName() + (args[0] instanceof String ? " by identifier" : ""));
         }
         try
         {
            Object result = method.invoke(target, args);
            return result instanceof WorkspaceStorageConnection
               ? recordReads(WorkspaceStorageConnection.class, (WorkspaceStorageConnection)result, reads) : result;
         }
         catch (InvocationTargetException e)
         {
            throw e.getCause();
         }
      });
   }

   /**
    * Creates and saves a parent with its own permission entries, below it a node with none of the mixin types of the
    * ACL, having a child.
    *
    * @return the paths of the node and of its child
    */
   private String[] createPlainNodeWithChild(String name) throws Exception
   {
      NodeImpl parent = (NodeImpl)accessTestRoot.addNode(name);
      parent.addMixin("exo:privilegeable");
      parent.setPermission(session.getUserID(), PermissionType.ALL);
      parent.removePermission(IdentityConstants.ANY);
      NodeImpl node = (NodeImpl)parent.addNode("node");
      node.addNode("child");
      session.save();
      String[] paths = {node.getPath(), node.getPath() + "/child"};
      readACLs(paths);
      return paths;
   }

   private interface Changes
   {
      void save() throws Exception;
   }

   /**
    * Runs the given saves in one user transaction, so that the cache receives their changes logs together.
    */
   private void inOneTransaction(Changes changes) throws Exception
   {
      UserTransaction transaction =
         ((TransactionService)container.getComponentInstanceOfType(TransactionService.class)).getUserTransaction();
      transaction.begin();
      boolean committed = false;
      try
      {
         changes.save();
         transaction.commit();
         committed = true;
      }
      finally
      {
         if (!committed && transaction.getStatus() != Status.STATUS_NO_TRANSACTION)
         {
            transaction.rollback();
         }
      }
   }

   private void removeFromCache(String id) throws Exception
   {
      WorkspaceStorageCache wsCache = workspaceCache();
      ItemData data = wsCache.get(id);
      assertNotNull("The item is cached", data);
      wsCache.remove(id, data);
      assertNull("The item is no more cached", wsCache.get(id));
   }

   /**
    * Removes from the cache what the changes of permissions concern, without waiting for the pass in the background, then
    * has the cache hold the given nodes, as read from the storage.
    */
   private void cacheAgain(String... paths) throws Exception
   {
      TesterISPNCacheWorkspaceStorageCache.removeChangedNodes(workspaceCache());
      for (String path : paths)
      {
         readACLs(path);
      }
   }

   private String[] treePaths(String parentPath)
   {
      return new String[]{parentPath + "/node", parentPath + "/node/child", parentPath + "/node/entriesChild",
         parentPath + "/node/ownerChild"};
   }

   private void addReaderInAnotherSession(String path, String identity) throws Exception
   {
      Session other = repository.login(credentials, "ws");
      try
      {
         ((NodeImpl)other.getItem(path)).setPermission(identity, new String[]{PermissionType.READ});
         other.save();
      }
      finally
      {
         other.logout();
      }
   }

   /**
    * The ACL of each node, read with a new session.
    */
   private List<String> readACLs(String... paths) throws Exception
   {
      Session reader = repository.login(credentials, "ws");
      try
      {
         List<String> acls = new ArrayList<String>();
         for (String path : paths)
         {
            AccessControlList acl = ((NodeImpl)reader.getItem(path)).getACL();
            acls.add(path + " owner " + acl.getOwner() + " " + entries(acl));
         }
         return acls;
      }
      finally
      {
         reader.logout();
      }
   }

   /**
    * Checks that the ACLs given by the cache are the ones read from the storage.
    */
   private void assertCachedACLsAsStored(String... paths) throws Exception
   {
      List<String> cached = readACLs(paths);
      cleanWorkspaceCache();
      assertEquals("ACLs of the cache", readACLs(paths), cached);
   }

   /**
    * Creates and saves a parent on which "john" has every right and a node below it, as
    * {@link #createNodeBelowParentOfJohn(String, boolean, String[], String[])}.
    * 
    * @return the path of the node
    */
   private String createNodeBelowParentOfJohn(String name, boolean owneable, String[] johnPermissions)
      throws Exception
   {
      return createNodeBelowParentOfJohn(name, owneable, PermissionType.ALL, johnPermissions);
   }

   /**
    * Creates and saves a parent on which "john" has the given permissions and a node below it, exo:privilegeable and
    * possibly exo:owneable, whose owner is the session user, and which gives "john" the given permissions, or the ones
    * of the parent when they are null.
    * 
    * @return the path of the node
    */
   private String createNodeBelowParentOfJohn(String name, boolean owneable, String[] johnPermissionsOnParent,
      String[] johnPermissions) throws Exception
   {
      NodeImpl parent = (NodeImpl)accessTestRoot.addNode(name);
      parent.addMixin("exo:privilegeable");
      parent.setPermission(session.getUserID(), PermissionType.ALL);
      parent.setPermission("john", johnPermissionsOnParent);
      parent.removePermission(IdentityConstants.ANY);

      NodeImpl node = (NodeImpl)parent.addNode("node");
      if (owneable)
      {
         node.addMixin("exo:owneable");
      }
      node.addMixin("exo:privilegeable");
      if (johnPermissions != null)
      {
         node.removePermission("john");
         node.setPermission("john", johnPermissions);
      }
      session.save();
      return node.getPath();
   }

   /**
    * Removes the mixin type from the node with the session of "john", who is refused when removing it, and checks that
    * the node still has it.
    */
   private void assertRemoveMixinRefused(String mixin, String nodePath) throws Exception
   {
      Session johnSession = repository.login(new CredentialsImpl("john", "exo".toCharArray()), "ws");
      try
      {
         NodeImpl node = (NodeImpl)johnSession.getItem(nodePath);
         try
         {
            node.removeMixin(mixin);
            fail("john is not allowed to remove " + mixin + " from " + nodePath);
         }
         catch (AccessDeniedException e)
         {
            // refused when removing the mixin type, before anything is saved
         }
      }
      finally
      {
         johnSession.logout();
      }

      assertNodeHasMixin(mixin, nodePath);
   }

   /**
    * Checks, with a new session, that the node has the mixin type.
    */
   private void assertNodeHasMixin(String mixin, String nodePath) throws Exception
   {
      Session reader = repository.login(credentials, "ws");
      try
      {
         assertTrue(mixin + " is still on the node", ((NodeImpl)reader.getItem(nodePath)).isNodeType(mixin));
      }
      finally
      {
         reader.logout();
      }
   }

   /**
    * Creates and saves the tree used to remove mixin types: a parent with its own permission entries, "john" being
    * allowed to read, and below it a node with its own owner and its own permission entries, "mary" being allowed to
    * read, having three children: one inheriting from it, one with its own permission entries, "bob" being allowed to
    * read, and one with its own owner.
    * 
    * @return the path of the parent
    */
   private String createACLTree(String name) throws Exception
   {
      NodeImpl parent = (NodeImpl)accessTestRoot.addNode(name);
      parent.addMixin("exo:privilegeable");
      parent.setPermission(session.getUserID(), PermissionType.ALL);
      parent.setPermission("john", new String[]{PermissionType.READ});
      parent.removePermission(IdentityConstants.ANY);

      NodeImpl node = (NodeImpl)parent.addNode("node");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");
      node.setPermission(session.getUserID(), PermissionType.ALL);
      node.setPermission("mary", new String[]{PermissionType.READ});
      node.removePermission(IdentityConstants.ANY);
      node.removePermission("john");

      node.addNode("child");

      NodeImpl entriesChild = (NodeImpl)node.addNode("entriesChild");
      entriesChild.addMixin("exo:privilegeable");
      entriesChild.setPermission(session.getUserID(), PermissionType.ALL);
      entriesChild.setPermission("bob", new String[]{PermissionType.READ});
      entriesChild.removePermission(IdentityConstants.ANY);
      entriesChild.removePermission("mary");

      NodeImpl ownerChild = (NodeImpl)node.addNode("ownerChild");
      ownerChild.addMixin("exo:owneable");

      session.save();
      return parent.getPath();
   }

   /**
    * Checks, with a new session, the ACL of the node and of its children created by
    * {@link #createACLTree(String)}: the node and its child inheriting from it have the given owner and permission
    * entries, the child with its own permission entries keeps them with the owner of the node, the child with its own
    * owner keeps it with the permission entries of the node.
    */
   private void assertACLs(String message, String parentPath, String nodeOwner, Set<String> nodeEntries)
      throws Exception
   {
      Session reader = repository.login(credentials, "ws");
      try
      {
         for (String name : new String[]{"node", "node/child"})
         {
            AccessControlList acl = ((NodeImpl)reader.getItem(parentPath + "/" + name)).getACL();
            assertEquals(message + ", owner of " + name, nodeOwner, acl.getOwner());
            assertEquals(message + ", permissions of " + name, nodeEntries, entries(acl));
         }
         AccessControlList acl = ((NodeImpl)reader.getItem(parentPath + "/node/entriesChild")).getACL();
         assertEquals(message + ", owner of entriesChild", nodeOwner, acl.getOwner());
         assertEquals(message + ", permissions of entriesChild", entries("bob"), entries(acl));

         acl = ((NodeImpl)reader.getItem(parentPath + "/node/ownerChild")).getACL();
         assertEquals(message + ", owner of ownerChild", session.getUserID(), acl.getOwner());
         assertEquals(message + ", permissions of ownerChild", nodeEntries, entries(acl));
      }
      finally
      {
         reader.logout();
      }
   }

   /**
    * The permission entries of the session user, who may do everything, and the one of the given identity, who may
    * read.
    */
   private Set<String> entries(String identity)
   {
      Set<String> entries = new TreeSet<String>();
      for (String permission : PermissionType.ALL)
      {
         entries.add(session.getUserID() + " " + permission);
      }
      entries.add(identity + " " + PermissionType.READ);
      return entries;
   }

   private Set<String> entries(AccessControlList acl)
   {
      Set<String> entries = new TreeSet<String>();
      for (AccessControlEntry entry : acl.getPermissionEntries())
      {
         entries.add(entry.getAsString());
      }
      return entries;
   }

   /**
    * Removes all the items from the cache of the workspace, so that they are read again from the storage.
    */
   private void cleanWorkspaceCache() throws Exception
   {
      WorkspaceStorageCache wsCache = workspaceCache();
      assertTrue("The cache of the workspace must be able to be cleaned", wsCache instanceof Backupable);
      ((Backupable)wsCache).clean();
   }

   private WorkspaceStorageCache workspaceCache()
   {
      WorkspaceContainerFacade wsc = repository.getWorkspaceContainer("ws");
      return (WorkspaceStorageCache)wsc.getComponent(WorkspaceStorageCache.class);
   }
}
