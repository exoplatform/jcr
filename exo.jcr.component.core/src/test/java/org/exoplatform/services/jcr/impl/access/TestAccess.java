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
import org.exoplatform.services.jcr.access.AccessManager;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.core.CredentialsImpl;
import org.exoplatform.services.jcr.core.ExtendedNode;
import org.exoplatform.services.jcr.core.nodetype.ExtendedNodeTypeManager;
import org.exoplatform.services.jcr.core.nodetype.NodeTypeDataManager;
import org.exoplatform.services.jcr.impl.core.NodeImpl;
import org.exoplatform.services.jcr.impl.core.SessionImpl;
import org.exoplatform.services.security.Identity;
import org.exoplatform.services.security.IdentityConstants;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.AccessControlException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.jcr.AccessDeniedException;
import javax.jcr.ImportUUIDBehavior;
import javax.jcr.Node;
import javax.jcr.NodeIterator;
import javax.jcr.PathNotFoundException;
import javax.jcr.Property;
import javax.jcr.PropertyIterator;
import javax.jcr.ReferentialIntegrityException;
import javax.jcr.RepositoryException;
import javax.jcr.Session;
import javax.jcr.query.Query;
import javax.jcr.version.Version;

/**
 * Created by The eXo Platform SAS.<br>
 * Prerequisite: enable access control i.e.
 * <access-control>optional</access-control>
 * 
 * @author Gennady Azarenkov
 * @version $Id: TestAccess.java 14515 2008-05-20 11:45:21Z ksm $
 */

public class TestAccess extends BaseStandaloneTest
{

   /** john's own personal folder, in the readable form of the default access manager. */
   private static final String JOHN_PERSONAL_FOLDER = "/Users/j___/jo___/joh___/john";

   /** A space's drive. */
   private static final String SPACE_DRIVE = "/Groups/spaces/team/Documents";

   private ExtendedNode accessTestRoot;

   /** Path of accessTestRoot, relative to the root node. */
   private String accessTestRootPath;

   @Override
   public void setUp() throws Exception
   {
      super.setUp();
      // in the administrator's own personal folder, where the owner of a node has every right
      accessTestRootPath =
         session.getAccessManager().getPersonalFolderPath(session.getUserID()).substring(1) + "/accessTestRoot";
      accessTestRoot = (ExtendedNode)getOrCreatePath("/" + accessTestRootPath);
   }

   @Override
   protected void tearDown() throws Exception
   {
      // accessTestRoot.remove();
      // session.save();
      super.tearDown();
   }

   @Override
   public String getRepositoryName()
   {
      return "db1";
   }

   /**
    * tests default permission (if node is not exo:accessControllable)
    * 
    * @throws Exception
    */
   public void testNoAccessControllable() throws Exception
   {
      AccessControlList acl = ((ExtendedNode)root).getACL();
      assertEquals(IdentityConstants.SYSTEM, acl.getOwner());
      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());
   }

   /**
    * tests default permission for exo:owneable node
    * 
    * @throws Exception
    */
   public void testOwneable() throws Exception
   {
      ExtendedNode node = (ExtendedNode)session.getRootNode().addNode("testACNode");
      node.addMixin("exo:owneable");
      AccessControlList acl = node.getACL();
      assertEquals(session.getUserID(), acl.getOwner());
      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());
   }

   /**
    * tests default permission for exo:privilegeable node
    * 
    * @throws Exception
    */
   public void testPrivilegeable() throws Exception
   {
      ExtendedNode node = (ExtendedNode)session.getRootNode().addNode("testACNode");
      node.addMixin("exo:privilegeable");
      AccessControlList acl = node.getACL();
      assertEquals(IdentityConstants.SYSTEM, acl.getOwner());
      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());
   }

   /**
    * test permission for default exo:accessControllable node - i.e. if just
    * node.addMixin("exo:accessControllable");
    * 
    * @throws Exception
    */
   public void testDefaultAccessControllable() throws Exception
   {
      ExtendedNode node = (ExtendedNode)session.getRootNode().addNode("testACNode");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      AccessControlList acl = node.getACL();
      assertEquals(session.getUserID(), acl.getOwner());

      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());

      // the same after save() and re-retrieve
      session.save();
      node = (ExtendedNode)session.getRootNode().getNode("testACNode");

      Session session1 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      session1.getRootNode().getNode("testACNode");

      acl = node.getACL();
      assertEquals(session.getUserID(), acl.getOwner());

      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());
   }

   /**
    * tests if persmission are saved permanently
    * 
    * @throws Exception
    */
   public void testIfPermissionSaved() throws Exception
   {
      NodeImpl node = (NodeImpl)accessTestRoot.addNode("testIfPermissionSaved");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      session.save();
      if (log.isDebugEnabled())
      {
         log.debug("NODE PERM 1 >>> " + node.getACL().dump());
      }
      // change permission
      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", new String[]{PermissionType.ADD_NODE, PermissionType.READ});
      node.setPermissions(perm);

      // showPermissions("accessTestRoot/testIfPermissionSaved");

      if (log.isDebugEnabled())
      {
         log.debug("NODE PERM 1 >>> " + node.getACL().dump());
      }

      session.save();

      if (log.isDebugEnabled())
      {
         log.debug("NODE PERM 2 >>> " + node.getACL().dump());
      }

      // get node in new session
      NodeImpl testNode =
         (NodeImpl)repository.getSystemSession().getRootNode().getNode(accessTestRootPath + "/testIfPermissionSaved");

      if (log.isDebugEnabled())
      {
         log.debug("NODE PERM 4 >>> " + node.getACL().dump());
      }

      if (log.isDebugEnabled())
      {
         log.debug("TEST PERM >>> " + testNode.getACL().dump());
      }

      showPermissions(accessTestRootPath + "/testIfPermissionSaved");

      AccessControlList acl = testNode.getACL();

      // ACL should be:
      // Owner = exo
      // ADD_NODE and READ permissions for john
      assertEquals(session.getUserID(), acl.getOwner());

      assertEquals(2, acl.getPermissionEntries().size());
      List<AccessControlEntry> entries = acl.getPermissionEntries();
      assertEquals("john", entries.get(0).getIdentity());
      assertEquals(PermissionType.ADD_NODE, entries.get(0).getPermission());
      assertEquals(PermissionType.READ, entries.get(1).getPermission());
   }

   /**
    * tests child-parent permission inheritance
    * 
    * @throws Exception
    */
   public void testPermissionInheritance() throws Exception
   {
      NodeImpl node = (NodeImpl)accessTestRoot.addNode("testPermissionInheritance");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      // change permission
      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", new String[]{PermissionType.ADD_NODE, PermissionType.READ});
      node.setPermissions(perm);
      // AccessControlList acl = node.getACL();

      // add child node and test if acl is equal to parent
      NodeImpl node1 = (NodeImpl)node.addNode("node1");
      // AccessControlList acl = node1.getACL();
      assertEquals(node.getACL(), node1.getACL());

      // add grandchild node and test if acl is equal to grandparent
      NodeImpl node2 = (NodeImpl)node1.addNode("node1");
      assertEquals(node.getACL(), node2.getACL());
   }

   /**
    * tests session.checkPermission() method
    * 
    * @throws Exception
    */
   public void testSessionCheckPermission() throws Exception
   {
      NodeImpl node = (NodeImpl)accessTestRoot.addNode("testSessionCheckPermission");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      // change permission
      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", new String[]{PermissionType.ADD_NODE, PermissionType.READ});
      node.setPermissions(perm);
      session.save();

      // showPermissions("accessTestRoot/testSessionCheckPermission");

      // ACL is:
      // Owner = exo
      // ADD_NODE and READ permissions for john
      // check permission for john - ADD_NODE and READ allowed
      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      session1.checkPermission("/" + accessTestRootPath + "/testSessionCheckPermission", PermissionType.READ);
      try
      {
         session1.checkPermission("/" + accessTestRootPath + "/testSessionCheckPermission", PermissionType.SET_PROPERTY);
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
      }

      // check permission for exo2 - nothing allowed
      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      try
      {
         session2.checkPermission("/" + accessTestRootPath + "/testSessionCheckPermission", PermissionType.READ);
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
      }
   }

   /**
    * tests READ permission
    * 
    * @throws Exception
    */
   public void testRead() throws Exception
   {
      NodeImpl node = (NodeImpl)accessTestRoot.addNode("testRead");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      // change permission
      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", new String[]{PermissionType.READ});
      node.setPermissions(perm);
      node.addNode("node1");
      session.save();

      // ACL is:
      // Owner = exo
      // READ permissions for john

      // check permission for john - READ allowed
      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      session1.getItem("/" + accessTestRootPath + "/testRead");
      session1.getItem("/" + accessTestRootPath + "/testRead/jcr:primaryType");
      session1.getItem("/" + accessTestRootPath + "/testRead/node1");
      // primartType, mixinTypes, permissions, owner
      assertEquals(4, ((Node)session1.getItem("/" + accessTestRootPath + "/testRead")).getProperties().getSize());

      Node n1 = (Node)session1.getItem("/" + accessTestRootPath);
      assertEquals(1, n1.getNodes().getSize());

      // check permission for exo2 - nothing allowed
      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      try
      {
         session2.getItem("/" + accessTestRootPath + "/testRead");
         fail("AccessDeniedException should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
      }
      Node n2 = (Node)session2.getItem("/" + accessTestRootPath);
      assertEquals(0, n2.getNodes().getSize());

      // ... test inheritanse
      try
      {
         session2.getItem("/" + accessTestRootPath + "/testRead/node1");
         fail("AccessDeniedException should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
      }
   }

   public void testAddNode() throws Exception
   {
      // ExtendedNode node =
      // (ExtendedNode)session.getRootNode().addNode("testAddNode");
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testAddNode");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      // perm.put("john", PermissionType.ALL);
      perm.put("john", new String[]{PermissionType.ADD_NODE, PermissionType.READ});
      perm.put("mary", new String[]{PermissionType.READ});
      node.setPermissions(perm);
      session.save();

      // ACL is:
      // Owner = exo
      // READ, ADD_NODE permissions for john
      // READ permissions for exo2

      // [PN] 19.06.07 owner it's by whom session was open
      // assertEquals("exo",((ExtendedNode)accessTestRoot.getNode("testAddNode")).
      // getACL().getOwner());
      assertEquals(credentials.getUserID(), ((ExtendedNode)accessTestRoot.getNode("testAddNode")).getACL().getOwner());

      accessTestRoot.getNode("testAddNode").addNode("ownersNode");
      session.save();

      Session session1 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));

      session1.getRootNode().getNode(accessTestRootPath + "/testAddNode").addNode("illegal");

      try
      {
         session1.save();
         fail("AccessDeniedException should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
         session1.refresh(false);
      }

      session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      session1.getRootNode().getNode(accessTestRootPath + "/testAddNode").addNode("legal");
      session1.save();

      NodeImpl addNode = (NodeImpl)session1.getRootNode().getNode(accessTestRootPath + "/testAddNode");
      addNode.setProperty("illegal", "test");
      try
      {
         session1.save();
         fail("AccessDeniedException should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
         session1.refresh(false);
      }
   }

   public void testModifyAndReadItem() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testModifyAndReadNode");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", PermissionType.ALL);
      perm.put("mary", new String[]{PermissionType.READ});
      node.setPermissions(perm);
      session.save();

      // ACL is:
      // Owner = exo
      // ALL permissions for john
      // READ permissions for exo2

      assertEquals(credentials.getUserID(), ((ExtendedNode)session.getRootNode().getNode(
         accessTestRootPath + "/testModifyAndReadNode")).getACL().getOwner());
      session.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").addNode("ownersNode");
      session.save();

      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));

      session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      session1.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").setProperty("legal", "test");
      session1.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").setProperty("illegal", "test");
      session1.save();

      // session.getItem("/accessTestRoot/testModifyAndReadNode/legal");

      session1.getRootNode().getProperty(accessTestRootPath + "/testModifyAndReadNode/legal").remove();
      session1.save();

      // john
      session1.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").getProperty("illegal");
      assertEquals(1, session1.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").getProperties("illegal")
         .getSize());

      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      session2.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").getProperty("illegal").remove();

      try
      {
         // exo2
         session2.save();
         fail("PathNotFoundException or AccessDenied should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
         session2.refresh(false);
         session1.save();
      }

      session2.getRootNode().getNode(accessTestRootPath + "/testModifyAndReadNode").setProperty("illegal2", "test");
      try
      {
         session2.save();
         fail("PathNotFoundException or AccessDenied should have been thrown ");
      }
      catch (AccessDeniedException e)
      {
         session2.refresh(false);
      }
   }

   public void testCheckAndCleanPermissions() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testCheckAndCleanPermissions");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      HashMap<String, String[]> perm = new HashMap<String, String[]>();
      perm.put("john", PermissionType.ALL);
      perm.put("mary", new String[]{PermissionType.READ});
      node.setPermissions(perm);
      session.save();

      // ACL is:
      // Owner = exo
      // ALL permissions for john
      // READ permissions for exo2

      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));

      session1.checkPermission("/" + accessTestRootPath + "/testCheckAndCleanPermissions", PermissionType.ADD_NODE);

      try
      {
         session2.checkPermission("/" + accessTestRootPath + "/testCheckAndCleanPermissions", PermissionType.ADD_NODE);
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
      }
      session2.checkPermission("/" + accessTestRootPath + "/testCheckAndCleanPermissions", PermissionType.READ);

      // try to re set permissions
      ExtendedNode node2 = (ExtendedNode)session2.getRootNode().getNode(accessTestRootPath + "/testCheckAndCleanPermissions");

      try
      {
         // no set_property permission
         node2.setPermissions(perm);
         session2.save();
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
         session2.refresh(false);
      }

      // get current permissions
      AccessControlList acl = node2.getACL();
      assertEquals(credentials.getUserID(), acl.getOwner());
      assertEquals(5, acl.getPermissionEntries().size());

      try
      {
         // clean acl
         node2.clearACL();
         session2.save();
         fail("AccessControlException should have been thrown ");
      }
      catch (AccessControlException e)
      {
         session2.refresh(false);
      }

      ExtendedNode node1 = (ExtendedNode)session1.getRootNode().getNode(accessTestRootPath + "/testCheckAndCleanPermissions");
      node1.clearACL();
      session1.save();
      // default
      acl = node1.getACL();
      assertEquals(credentials.getUserID(), acl.getOwner());
      assertEquals(PermissionType.ALL.length, acl.getPermissionEntries().size());
      assertEquals(PermissionType.ALL[0], acl.getPermissionEntries().get(0).getPermission());
   }

   public void testPrivilegeableAddNode() throws Exception
   {
      Node node = session.getRootNode().addNode("testACNode");
      node.addMixin("exo:privilegeable");
      try
      {
         node.addNode("privilegeable");
         session.save();
      }
      catch (AccessControlException e)
      {
         fail("AccessControlException should not have been thrown ");
      }
      try
      {
         session.getRootNode().getNode("testACNode/privilegeable");

      }
      catch (RepositoryException e)
      {
         fail("PathNotFoundException or AccessDenied  should not have been thrown ");
      }
   }

   public void testAddSaveAndRead() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testSetAndRemovePermission");
      node.addMixin("exo:privilegeable");
      node.setPermission("john", PermissionType.ALL);
      String owner = node.getACL().getOwner();
      assertEquals(8, node.getACL().getPermissionEntries().size());
      accessTestRoot.save();
      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      NodeImpl node1 = (NodeImpl)session1.getRootNode().getNode(accessTestRootPath + "/testSetAndRemovePermission");
      assertEquals(8, node1.getACL().getPermissionEntries().size());
      assertEquals(node1.getACL().getOwner(), owner);
   }

   public void testSetAndRemovePermission() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testSetAndRemovePermission");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      node.setPermission("john", PermissionType.ALL);
      assertEquals(PermissionType.ALL.length * 2, node.getACL().getPermissionEntries().size());

      // ("Access contr " +
      // node.isNodeType("exo:accessControllable"));
      node.setPermission("mary", new String[]{PermissionType.READ});
      assertEquals(PermissionType.ALL.length * 2 + 1, node.getACL().getPermissionEntries().size());

      node.removePermission("john");
      assertEquals(PermissionType.ALL.length + 1, node.getACL().getPermissionEntries().size());
   }

   /**
    * check if the setPermission(String identity, String[] permission) completely
    * replace permissions of the identity.
    * 
    * @throws Exception
    */
   public void testReplacePermission() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testReplacePermission");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      node.setPermission("john", PermissionType.ALL);
      assertEquals(PermissionType.ALL.length * 2, node.getACL().getPermissionEntries().size());

      // System.out.println("Access contr " +
      // node.isNodeType("exo:accessControllable"));

      node.setPermission("john", new String[]{PermissionType.READ});
      assertEquals(PermissionType.ALL.length + 1, node.getACL().getPermissionEntries().size());

      node.removePermission("john");
      assertEquals(PermissionType.ALL.length, node.getACL().getPermissionEntries().size());
   }

   /**
    * check if the removePermission(String identity, String permission) remove
    * specified permissions of the identity.
    * 
    * @throws Exception
    */
   public void testRemoveSpecified() throws Exception
   {
      AccessManager accessManager = ((SessionImpl)accessTestRoot.getSession()).getAccessManager();

      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testRemoveSpecified");
      // node.addMixin("exo:accessControllable");
      node.addMixin("exo:owneable");
      node.addMixin("exo:privilegeable");

      node.setPermission("john", PermissionType.ALL);
      assertEquals(PermissionType.ALL.length * 2, node.getACL().getPermissionEntries().size());

      node.setPermission("mary", PermissionType.ALL);
      accessTestRoot.save();

      Session session1 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      ExtendedNode testRemoveSpecifiedNode =
         (ExtendedNode)session1.getRootNode().getNode(accessTestRootPath).getNode("testRemoveSpecified");
      testRemoveSpecifiedNode.removePermission(IdentityConstants.ANY);

      assertTrue(accessManager.hasPermission(testRemoveSpecifiedNode.getACL(), PermissionType.READ,
         new Identity("john")));

      testRemoveSpecifiedNode.removePermission("john", PermissionType.READ);
      assertTrue(accessManager.hasPermission(testRemoveSpecifiedNode.getACL(), PermissionType.SET_PROPERTY,
         new Identity("john")));

      assertFalse(accessManager.hasPermission(testRemoveSpecifiedNode.getACL(), PermissionType.READ, new Identity(
         "john")));

      assertTrue(accessManager.hasPermission(testRemoveSpecifiedNode.getACL(), PermissionType.READ,
         new Identity("mary")));

      // assertFalse(accessManager.hasPermission(testRemoveSpecifiedNode.getACL(),
      // PermissionType.READ,
      // SystemIdentity.ANY));

      testRemoveSpecifiedNode.remove();
      session1.save();
   }

   public void testOperationsByOwner() throws Exception
   {
      Session session1 = loginAsJohn();
      Node testByOwnerNode = createNodeOwnedByJohnReadableOnly(session1, JOHN_PERSONAL_FOLDER);
      try
      {
         Property prop = testByOwnerNode.setProperty("prop1", "val1");
         session1.save();
         prop.remove();
         session1.save();
         Node test2 = testByOwnerNode.addNode("test2");
         session1.save();
         test2.remove();
         session1.save();
      }
      catch (AccessControlException e)
      {
         fail("AccessControlException should not have been thrown ");
      }

      //john is node owner in his own personal folder so he can remove no matter what permission are assigned to node
      testByOwnerNode.remove();
      session1.save();
      session1.logout();
   }

   /**
    * Outside the owner's own personal folder, the owner has what the access
    * list gives them, and nothing more by ownership (EXO-95007).
    */
   public void testOperationsByOwnerOutsideOwnPersonalFolder() throws Exception
   {
      Session session1 = loginAsJohn();
      Node testByOwnerNode = createNodeOwnedByJohnReadableOnly(session1, SPACE_DRIVE);
      try
      {
         // the list gives john read
         assertEquals("testByOwnerNode", testByOwnerNode.getName());

         assertRefused(() -> {
            testByOwnerNode.setProperty("prop1", "val1");
            session1.save();
         });
         session1.refresh(false);
         assertRefused(() -> {
            testByOwnerNode.addNode("test2");
            session1.save();
         });
         session1.refresh(false);
         assertRefused(() -> {
            testByOwnerNode.addMixin("mix:referenceable");
            session1.save();
         });
         session1.refresh(false);
         assertRefused(() -> {
            testByOwnerNode.remove();
            session1.save();
         });
      }
      finally
      {
         session1.logout();
      }
   }

   /**
    * Each core check passes the path of the node whose list it checks: a node
    * john owns but whose list does not name him, in a folder of his own personal
    * folder, is listed, found by a query and accepts what he adds, sets or
    * removes; the same node in a space's drive does none of these (EXO-95007).
    */
   public void testOwnershipChecksUseTheNodePath() throws Exception
   {
      assertOwnershipChecks(JOHN_PERSONAL_FOLDER, true);
      assertOwnershipChecks(SPACE_DRIVE, false);
   }

   private void assertOwnershipChecks(String folderPath, boolean granted) throws Exception
   {
      Session session1 = loginAsJohn();
      // a folder john may read, holding a node he owns that names only the administrator
      Node folder = createNodeOwnedByJohnReadableOnly(session1, folderPath);
      String hiddenPath = createNodeOwnedByJohnNamingOnlyRoot(session1, folder);
      session1.logout();

      session1 = loginAsJohn();
      try
      {
         Node folder1 = (Node)session1.getItem(folder.getPath());

         // NodeImpl's listing of children
         assertEquals(folderPath, granted, folder1.hasNodes() && folder1.getNodes().hasNext());
         // QueryResultImpl's filter
         NodeIterator found =
            session1.getWorkspace().getQueryManager()
               .createQuery("SELECT * FROM nt:base WHERE jcr:path = '" + hiddenPath + "'", Query.SQL).execute()
               .getNodes();
         assertEquals(folderPath, granted, found.hasNext());
         // SessionImpl#checkPermission, on a path below the node, answered for the node
         assertEquals(folderPath, granted, isPermitted(session1, hiddenPath + "/child", PermissionType.ADD_NODE));
         assertEquals(folderPath, granted, isPermitted(session1, hiddenPath, PermissionType.SET_PROPERTY));

         if (granted)
         {
            Node hidden = (Node)session1.getItem(hiddenPath);
            // NodeImpl#checkPermission
            ((ExtendedNode)hidden).checkPermission(PermissionType.REMOVE);
            // the save-time checks: add node, set property, add mixin, remove
            hidden.addNode("child");
            hidden.setProperty("prop1", "val1");
            session1.save();
            hidden.addMixin("mix:referenceable");
            hidden.addMixin("mix:lockable");
            session1.save();
            // NodeImpl's listings by name pattern and of properties
            assertTrue(folder1.getNodes("hidden").hasNext());
            assertTrue(hidden.getProperties().hasNext());
            assertTrue(hidden.getProperties("prop*").hasNext());
            // SessionDataManager#getReferences, on a property of a node john owns
            Node target = hidden.addNode("target");
            target.addMixin("mix:referenceable");
            session1.save();
            hidden.setProperty("ref", target);
            session1.save();
            assertEquals(1, target.getReferences().getSize());
            // ItemImpl#save reads the referencing property's parent: refused as referenced, not as unreadable
            try
            {
               target.remove();
               session1.save();
               fail("A referenced node should not be removed");
            }
            catch (ReferentialIntegrityException e)
            {
               session1.refresh(false);
            }
            hidden.getProperty("ref").remove();
            session1.save();
            // NodeImpl's lazy listing, used from the session's threshold of children on
            Node many = hidden.addNode("many");
            int threshold = SessionImpl.DEFAULT_LAZY_READ_THRESHOLD;
            for (int i = 0; i < threshold; i++)
            {
               many.addNode("child" + i);
            }
            session1.save();
            int listed = 0;
            for (NodeIterator children = many.getNodes(); children.hasNext(); children.nextNode())
            {
               listed++;
            }
            assertEquals(threshold, listed);
            // the same lazy listing for the properties of a node holding the threshold's count of them
            for (int i = 0; i < threshold; i++)
            {
               many.setProperty("property" + i, "value");
            }
            session1.save();
            int listedProperties = 0;
            for (PropertyIterator properties = many.getProperties("property*"); properties.hasNext(); properties
               .nextProperty())
            {
               listedProperties++;
            }
            assertEquals(threshold, listedProperties);
            // NodeImpl's locks
            hidden.lock(false, false);
            hidden.unlock();
            ((NodeImpl)hidden).lock(false, 60000L);
            hidden.unlock();
            // NodeImpl's versions, on a node inheriting the list and the owner
            Node versioned = hidden.addNode("versioned");
            versioned.addMixin("mix:versionable");
            session1.save();
            Version version = versioned.checkin();
            versioned.checkout();
            versioned.restore(version, true);
            // NodeImpl#restore to a path below a node john owns
            // a reference from outside its subtree: the restore's removal of it reads that property's parent
            hidden.setProperty("versionedRef", versioned);
            session1.save();
            try
            {
               hidden.restore(version, "restoredVersioned", true);
               fail("A referenced node should not be removed by a restore");
            }
            catch (ReferentialIntegrityException e)
            {
               session1.refresh(false);
            }
            hidden.getProperty("versionedRef").remove();
            session1.save();
            hidden.restore(version, "restoredVersioned", true);
            assertTrue(hidden.hasNode("restoredVersioned"));
            // NodeImpl's merge checks, each the method's first check: any refusal but the access check's
            Node restored = hidden.getNode("restoredVersioned");
            assertNotRefusedByAccess(() -> restored.cancelMerge(version));
            assertNotRefusedByAccess(() -> restored.doneMerge(version));
            assertNotRefusedByAccess(() -> restored.merge("noSuchWorkspace", true));
            session1.refresh(false);
            // SessionDataManager's check of a node added with an auto-created child
            registerTestNodeTypes();
            hidden.addNode("autoCreating", "exo:accessTestAutoCreating");
            session1.save();
            assertTrue(hidden.getNode("autoCreating").hasNode("exo:accessTestChild"));
            hidden.getNode("child").remove();
            session1.save();
            hidden.remove();
            session1.save();
         }
         else
         {
            try
            {
               session1.getItem(hiddenPath);
               fail("john should not read " + hiddenPath);
            }
            catch (PathNotFoundException | AccessDeniedException e)
            {
               // expected: the list does not name john
            }
         }
      }
      finally
      {
         session1.logout();
      }
   }

   /**
    * Registers a node type with an auto-created child, under names of this test
    * only: other test classes register their own types once per JVM, failing
    * when a type already exists.
    */
   private void registerTestNodeTypes() throws Exception
   {
      String nodeTypes =
         "<nodeTypes xmlns:nt=\"http://www.jcp.org/jcr/nt/1.0\">"
            + "<nodeType name=\"exo:accessTestChildType\" isMixin=\"false\" hasOrderableChildNodes=\"false\""
            + " primaryItemName=\"\"><supertypes><supertype>nt:base</supertype></supertypes></nodeType>"
            + "<nodeType name=\"exo:accessTestAutoCreating\" isMixin=\"false\" hasOrderableChildNodes=\"false\""
            + " primaryItemName=\"\"><supertypes><supertype>nt:base</supertype></supertypes><childNodeDefinitions>"
            + "<childNodeDefinition name=\"exo:accessTestChild\" defaultPrimaryType=\"exo:accessTestChildType\""
            + " autoCreated=\"true\" mandatory=\"false\" onParentVersion=\"COPY\" protected=\"false\""
            + " sameNameSiblings=\"false\"><requiredPrimaryTypes>"
            + "<requiredPrimaryType>exo:accessTestChildType</requiredPrimaryType></requiredPrimaryTypes>"
            + "</childNodeDefinition></childNodeDefinitions></nodeType></nodeTypes>";
      repositoryService.getCurrentRepository().getNodeTypeManager().registerNodeTypes(
         new ByteArrayInputStream(nodeTypes.getBytes(StandardCharsets.UTF_8)), ExtendedNodeTypeManager.IGNORE_IF_EXISTS,
         NodeTypeDataManager.TEXT_XML);
   }

   private Session loginAsJohn() throws RepositoryException
   {
      return repository.login(new CredentialsImpl("john", "exo".toCharArray()));
   }

   /**
    * Creates, in a new folder below the given path, a node john owns, then lets
    * the administrator restrict both lists to read for john.
    *
    * @return the node, read through john's session
    */
   private Node createNodeOwnedByJohnReadableOnly(Session session1, String parentPath) throws Exception
   {
      ExtendedNode parentSystem = (ExtendedNode)getOrCreatePath(parentPath).addNode("byOwner" + System.nanoTime());
      session.save();

      Node parent1 = (Node)session1.getItem(parentSystem.getPath());
      parent1.addMixin("exo:privilegeable");
      Node testByOwnerNode = parent1.addNode("testByOwnerNode");
      testByOwnerNode.addMixin("exo:owneable");
      testByOwnerNode.addMixin("exo:privilegeable");
      session1.save();

      // read again: the administrator's session sees the mixins john added
      session.refresh(false);
      parentSystem = (ExtendedNode)session.getItem(parentSystem.getPath());
      restrictToReadForJohn(parentSystem);
      restrictToReadForJohn((ExtendedNode)parentSystem.getNode("testByOwnerNode"));
      session.save();

      session1.refresh(false);
      return parent1.getNode("testByOwnerNode");
   }

   /**
    * Creates below a folder a node john owns whose list names only the
    * administrator.
    *
    * @return the node's path
    */
   private String createNodeOwnedByJohnNamingOnlyRoot(Session session1, Node folder) throws Exception
   {
      // john needs the right to add it: the administrator gives it, then takes it back
      ExtendedNode folderSystem = (ExtendedNode)session.getItem(folder.getPath());
      folderSystem.setPermission("john", PermissionType.ALL);
      session.save();
      // read again: john's session sees the entry the administrator added
      session1.refresh(false);
      Node hidden = ((Node)session1.getItem(folder.getPath())).addNode("hidden");
      hidden.addMixin("exo:owneable");
      hidden.addMixin("exo:privilegeable");
      session1.save();

      session.refresh(false);
      folderSystem = (ExtendedNode)session.getItem(folder.getPath());
      restrictToReadForJohn(folderSystem);
      ExtendedNode hiddenSystem = (ExtendedNode)folderSystem.getNode("hidden");
      hiddenSystem.setPermission(session.getUserID(), PermissionType.ALL);
      hiddenSystem.removePermission("john");
      hiddenSystem.removePermission(IdentityConstants.ANY);
      session.save();
      assertEquals("john", hiddenSystem.getACL().getOwner());
      return hiddenSystem.getPath();
   }

   private void restrictToReadForJohn(ExtendedNode node) throws RepositoryException
   {
      node.setPermission(session.getUserID(), PermissionType.ALL);
      node.removePermission("john");
      node.removePermission(IdentityConstants.ANY);
      node.setPermission("john", new String[]{PermissionType.READ});
   }

   private Node getOrCreatePath(String path) throws RepositoryException
   {
      Node node = session.getRootNode();
      for (String name : path.substring(1).split("/"))
      {
         node = node.hasNode(name) ? node.getNode(name) : node.addNode(name);
      }
      session.save();
      return node;
   }

   private static boolean isPermitted(Session session, String path, String action) throws RepositoryException
   {
      try
      {
         session.checkPermission(path, action);
         return true;
      }
      catch (AccessControlException e)
      {
         return false;
      }
   }

   private static void assertRefused(RepositoryOperation operation) throws Exception
   {
      try
      {
         operation.run();
         fail("The operation should have been refused");
      }
      catch (AccessDeniedException | AccessControlException e)
      {
         // expected
      }
   }

   private static void assertNotRefusedByAccess(RepositoryOperation operation) throws Exception
   {
      try
      {
         operation.run();
      }
      catch (AccessDeniedException e)
      {
         fail("The operation should not have been refused by the access check: " + e.getMessage());
      }
      catch (RepositoryException e)
      {
         // a refusal of the operation itself, after the access check
      }
   }

   @FunctionalInterface
   private interface RepositoryOperation
   {
      void run() throws Exception;
   }

   public void testRemoveExoOwnable() throws Exception
   {
      ExtendedNode testRoot = (ExtendedNode)accessTestRoot.addNode("testRemoveExoOwnable");
      testRoot.addMixin("exo:privilegeable");
      testRoot.setPermission("john", new String[]{PermissionType.READ,PermissionType.REMOVE, PermissionType.ADD_NODE,
         PermissionType.SET_PROPERTY});
      testRoot.setPermission(accessTestRoot.getSession().getUserID(), PermissionType.ALL);
      testRoot.removePermission(IdentityConstants.ANY);

      ExtendedNode subRoot = (ExtendedNode)testRoot.addNode("subroot");
      accessTestRoot.getSession().save();

      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      Node accessTestRoot1 = session1.getRootNode().getNode(accessTestRootPath);
      Node testRoot1 = accessTestRoot1.getNode("testRemoveExoOwnable");

      ExtendedNode subRoot1 = (ExtendedNode)testRoot1.getNode("subroot");
      subRoot1.addMixin("exo:owneable");
      assertEquals("john", subRoot1.getProperty("exo:owner").getString());
      assertEquals("john", subRoot1.getACL().getOwner());
      Node testNode = subRoot1.addNode("node");
      session1.save();
      session1.logout();

      Session session2 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));

      ExtendedNode subRoot2 =
         (ExtendedNode)session2.getRootNode().getNode(accessTestRootPath + "/testRemoveExoOwnable/subroot");
      assertEquals("john", subRoot2.getProperty("exo:owner").getString());
      assertEquals("john", subRoot2.getACL().getOwner());
      Node testNode2 = subRoot2.getNode("node");
      testNode2.remove();

      session2.save();

      testRoot.remove();
      accessTestRoot.getSession().save();
   }

   public void testAnonim() throws RepositoryException
   {
      ExtendedNode testNode = (ExtendedNode)accessTestRoot.addNode("testAnonim");
      // node.addMixin("exo:accessControllable");
      testNode.addMixin("exo:owneable");
      testNode.addMixin("exo:privilegeable");
      session.save();

      Session anonimSession = repository.login(new CredentialsImpl(IdentityConstants.ANONIM, "".toCharArray()));
      // try {
      // anonimSession.checkPermission(testNode.getPath(), PermissionType.READ);
      // anonimSession.getRootNode().getNode("."+testNode.getPath());
      // anonimSession.checkPermission(testNode.getPath(), PermissionType.REMOVE);
      // fail();
      // } catch (AccessControlException e) {
      // //ok
      // }

      testNode.setPermission(testNode.getSession().getUserID(), PermissionType.ALL);
      testNode.removePermission(IdentityConstants.ANY);
      session.save();
      try
      {
         anonimSession.checkPermission("." + testNode.getPath(), PermissionType.READ);
         fail();
      }
      catch (AccessControlException e)
      {

      }

      testNode.setPermission(IdentityConstants.ANY, new String[]{PermissionType.READ});
      session.save();

      try
      {
         anonimSession.checkPermission(testNode.getPath(), PermissionType.READ);
         anonimSession.getRootNode().getNode("." + testNode.getPath());
         anonimSession.checkPermission(testNode.getPath(), PermissionType.REMOVE);
         fail();
      }
      catch (AccessControlException e)
      {

      }
      testNode.removePermission(IdentityConstants.ANY);
      session.save();
      try
      {
         anonimSession.checkPermission("." + testNode.getPath(), PermissionType.READ);
         fail();
      }
      catch (AccessControlException e)
      {

      }
      testNode.setPermission(IdentityConstants.ANY, new String[]{PermissionType.READ, PermissionType.SET_PROPERTY,
         PermissionType.REMOVE});
      session.save();

      try
      {
         anonimSession.checkPermission(testNode.getPath(), PermissionType.READ);
         anonimSession.getRootNode().getNode("." + testNode.getPath());
         anonimSession.checkPermission(testNode.getPath(), PermissionType.SET_PROPERTY);
         anonimSession.checkPermission(testNode.getPath(), PermissionType.REMOVE);
         anonimSession.checkPermission(testNode.getPath(), PermissionType.ADD_NODE);
         fail();
      }
      catch (AccessControlException e)
      {

      }

      try
      {
         anonimSession.checkPermission(testNode.getPath(), PermissionType.READ + "," + PermissionType.ADD_NODE);
         fail();
      }
      catch (AccessControlException e)
      {

      }
      try
      {
         anonimSession.checkPermission(testNode.getPath(), PermissionType.CHANGE_PERMISSION);
         fail();
      }
      catch (AccessControlException e)
      {

      }
   }

   public void testDualCheckPermissions() throws Exception
   {
      ExtendedNode testRoot = (ExtendedNode)accessTestRoot.addNode("DualCheckPermissions");

      testRoot.addMixin("exo:privilegeable");
      testRoot.setPermission("john", new String[]{PermissionType.READ, PermissionType.ADD_NODE,
         PermissionType.SET_PROPERTY});
      testRoot.setPermission(accessTestRoot.getSession().getUserID(), PermissionType.ALL);
      testRoot.removePermission(IdentityConstants.ANY);
      accessTestRoot.save();

      AccessManager accessManager = ((SessionImpl)accessTestRoot.getSession()).getAccessManager();

      SessionImpl session1 = (SessionImpl)repository.login(new CredentialsImpl("john", "exo".toCharArray()));

      assertTrue(accessManager.hasPermission(testRoot.getACL(), new String[]{PermissionType.READ,
         PermissionType.ADD_NODE}, session1.getUserState().getIdentity()));

      assertTrue(accessManager.hasPermission(testRoot.getACL(), new String[]{PermissionType.READ,
         PermissionType.SET_PROPERTY}, session1.getUserState().getIdentity()));

      assertTrue(accessManager.hasPermission(testRoot.getACL(), new String[]{PermissionType.ADD_NODE,
         PermissionType.SET_PROPERTY}, session1.getUserState().getIdentity()));

      assertFalse(accessManager.hasPermission(testRoot.getACL(), new String[]{PermissionType.READ,
         PermissionType.REMOVE}, session1.getUserState().getIdentity()));
   }

   /**
    * Test possibility of removing of all permissions.
    * 
    * @throws Exception
    */
   public void testEmptyPermissions() throws Exception
   {
      ExtendedNode testRoot = (ExtendedNode)accessTestRoot.addNode("testEmptyPermissions");
      testRoot.addMixin("exo:privilegeable");
      session.save();

      testRoot.removePermission(IdentityConstants.ANY);

      try
      {
         session.checkPermission(testRoot.getPath(), PermissionType.READ);
         fail();
      }
      catch (AccessControlException e1)
      {
         // ok
      }

      try
      {
         session.save();
         fail();
      }
      catch (RepositoryException e)
      {
         // ok
      }

      session.refresh(false);

      ExtendedNode testRoot2 = (ExtendedNode)accessTestRoot.addNode("testEmptyPermissions2");
      testRoot2.addMixin("exo:privilegeable");
      session.save();

      testRoot2.setPermission(IdentityConstants.ANY, new String[]{});
      try
      {
         session.save();
         fail();
      }
      catch (RepositoryException e)
      {
         // ok
      }
   }

   /**
    * Testing of correct parsing of string representation of permissions values.
    * 
    * @throws Exception
    */
   public void testPerseEntries() throws Exception
   {
      ExtendedNode testRoot = (ExtendedNode)accessTestRoot.addNode("testPerseEntries");
      testRoot.addMixin("exo:privilegeable");
      session.save();

      testRoot.setPermission(IdentityConstants.ANY, PermissionType.ALL);
      session.save();

      session.checkPermission(testRoot.getPath(), PermissionType.ADD_NODE);
      session.checkPermission(testRoot.getPath(), PermissionType.SET_PROPERTY);
      session.checkPermission(testRoot.getPath(), PermissionType.READ);
      session.checkPermission(testRoot.getPath(), PermissionType.REMOVE);

      try
      {
         session.checkPermission(testRoot.getPath(), "bla-bla");
      }
      catch (AccessControlException e)
      {

      }
      try
      {
         session.checkPermission(testRoot.getPath(), "");
      }
      catch (AccessControlException e)
      {

      }
   }

   /**
    * Test possibility of removing of all user permissions.
    * 
    * @throws Exception
    */
   public void testRemoveAllPermissions() throws Exception
   {
      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      ExtendedNode testNode = (ExtendedNode)session1.getRootNode().addNode("testNode");
      testNode.addMixin("exo:privilegeable");
      session1.save();
      Map<String, String[]> permissions = new HashMap<String, String[]>();
      permissions.put("admin", PermissionType.ALL);

      testNode.setPermissions(permissions);

      try
      {
         testNode.addNode("d");
         session1.save();
         fail();
      }
      catch (AccessDeniedException e)
      {
         // ok
      }

      Node testNodeAdmin = session.getRootNode().getNode("testNode");
      testNodeAdmin.remove();
   }

   /**
    * Check permission after import
    * 
    * @throws Exception
    */
   public void testPermissionAfterImport() throws Exception
   {
      Session session1 = repository.login(new CredentialsImpl("root", "exo".toCharArray()));
      InputStream importStream = BaseStandaloneTest.class.getResourceAsStream("/import-export/testPermdocview.xml");
      session1.importXML("/", importStream, ImportUUIDBehavior.IMPORT_UUID_CREATE_NEW);
      session1.save();
      // After import
      ExtendedNode testNode = (ExtendedNode)session1.getItem("/a");
      List<AccessControlEntry> permsList = testNode.getACL().getPermissionEntries();
      int permsListTotal = 0;
      for (AccessControlEntry ace : permsList)
      {
         String id = ace.getIdentity();
         String permission = ace.getPermission();
         if (id.equals("*:/platform/administrators") || id.equals("root"))
         {
            assertTrue(permission.equals(PermissionType.READ) || permission.equals(PermissionType.REMOVE)
               || permission.equals(PermissionType.SET_PROPERTY) || permission.equals(PermissionType.ADD_NODE));
            permsListTotal++;
         }
         else if (id.equals("validator:/platform/users"))
         {
            assertTrue(permission.equals(PermissionType.READ) || permission.equals(PermissionType.SET_PROPERTY));
            permsListTotal++;
         }
      }
      assertEquals(10, permsListTotal);
      testNode.remove();
      session1.save();
   }

   public void testAccessControlEntryEquals() throws PathNotFoundException, RepositoryException
   {
      root.addNode("testNode");
      ExtendedNode testNode = (ExtendedNode)session.getItem("/testNode");
      AccessControlEntry perm = testNode.getACL().getPermissionEntries().get(0);

      assertTrue(perm.equals(perm));
      assertFalse(perm.equals(new Object()));
   }

   public void testAddMixinOwneable() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testSetOwneable");
      node.addMixin("exo:privilegeable");
      node.setPermission("john", new String[]{PermissionType.ADD_NODE,PermissionType.READ,PermissionType.REMOVE,PermissionType.SET_PROPERTY});
      node.setPermission(accessTestRoot.getSession().getUserID(), PermissionType.ALL);
      node.removePermission(IdentityConstants.ANY);
      session.save();

      Session session1 = repository.login(new CredentialsImpl("john", "exo".toCharArray()));
      ExtendedNode node1 = (ExtendedNode)session1.getRootNode().getNode(accessTestRootPath + "/testSetOwneable");

      try {
         node1.addMixin("exo:owneable");
         session1.save();
      }
      catch (AccessControlException e)
      {
         fail();
      }
      session1.logout();

      ExtendedNode node2 = (ExtendedNode)accessTestRoot.addNode("testSetOwneable1");
      node2.addMixin("exo:privilegeable");
      node2.setPermission("mary", new String[]{PermissionType.READ,PermissionType.SET_PROPERTY});
      node2.setPermission(accessTestRoot.getSession().getUserID(), PermissionType.ALL);
      node2.removePermission(IdentityConstants.ANY);
      session.save();

      Session session2 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      ExtendedNode node3 = (ExtendedNode)session2.getRootNode().getNode(accessTestRootPath + "/testSetOwneable1");

      try {
         node3.addMixin("exo:owneable");
         session2.save();
         fail();
      }
      catch (AccessControlException e)
      {
      }
      session2.logout();
      node.remove();
      node2.remove();
      session.save();

   }

   public void testAddMixinOwneable2() throws Exception
   {
      ExtendedNode node = (ExtendedNode)accessTestRoot.addNode("testSetOwneable");
      node.addMixin("exo:privilegeable");
      node.addMixin("exo:owneable");
      node.setPermission("mary", new String[]{PermissionType.READ,PermissionType.ADD_NODE,PermissionType.SET_PROPERTY});
      node.setPermission(accessTestRoot.getSession().getUserID(), PermissionType.ALL);
      node.removePermission(IdentityConstants.ANY);
      session.save();

      node.addNode("adminNode");
      session.save();

      Session session1 = repository.login(new CredentialsImpl("mary", "exo".toCharArray()));
      ExtendedNode node1 = (ExtendedNode)session1.getRootNode().getNode(accessTestRootPath + "/testSetOwneable/adminNode");

      try {
         node1.addMixin("exo:owneable");
         session1.save();
         node1.remove();
         session1.save();
         fail();
      }
      catch (AccessControlException e)
      {
         assertEquals(node1.getACL().getOwner(), "admin");
      }

      try {
         ExtendedNode node2= (ExtendedNode) node1.addNode("maryNode");
         node2.addMixin("exo:owneable");
         session1.save();
         assertEquals(node2.getACL().getOwner(), "mary");
      }
      catch (AccessControlException e)
      {
         fail();
      }
      session1.logout();
      node.remove();
      session.save();
   }

   private void showPermissions(String path) throws RepositoryException
   {
      NodeImpl node = (NodeImpl)this.repository.getSystemSession().getRootNode().getNode(path);
      AccessControlList acl = node.getACL();
      if (log.isDebugEnabled())
      {
         log.debug("DUMP: " + acl.dump());
      }
   }
}
