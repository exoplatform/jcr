/*
 * Copyright (C) 2026 eXo Platform SAS.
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

import java.util.Arrays;
import java.util.Collections;

import junit.framework.TestCase;

import org.exoplatform.services.jcr.access.AccessControlEntry;
import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.access.AccessManager;
import org.exoplatform.services.jcr.access.PermissionType;
import org.exoplatform.services.jcr.config.AccessManagerEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.datamodel.InternalQName;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.core.access.DefaultAccessManagerImpl;
import org.exoplatform.services.security.Identity;
import org.exoplatform.services.security.IdentityConstants;

/**
 * The access list's owner has every permission only on a node of their own
 * personal folder, in the one form the access manager is configured with
 * (EXO-95007). Elsewhere the owner has what the list's entries give them.
 */
public class TestAccessManagerOwnFolder extends TestCase
{

   private static final String[] ALL = PermissionType.ALL;

   private static final String[] READ = new String[]{PermissionType.READ};

   private AccessManager defaultAccessManager;

   @Override
   protected void setUp() throws Exception
   {
      super.setUp();
      defaultAccessManager = accessManager(null, null);
   }

   public void testOwnerHasEveryRightInOwnPersonalFolderForEveryIdLength() throws Exception
   {
      assertOwnerHasAll(defaultAccessManager, "a", "/Users/a");
      assertOwnerHasAll(defaultAccessManager, "a", "/Users/a/Private/doc");
      assertOwnerHasAll(defaultAccessManager, "bo", "/Users/b___/bo");
      assertOwnerHasAll(defaultAccessManager, "bo", "/Users/b___/bo/Public/doc");
      assertOwnerHasAll(defaultAccessManager, "bob", "/Users/b___/bo___/bob/Private/doc");
      assertOwnerHasAll(defaultAccessManager, "john", "/Users/j___/jo___/joh___/john/Private/doc");
      assertOwnerHasAll(defaultAccessManager, "johnny", "/Users/j___/jo___/joh___/johnny/Private/doc");
   }

   public void testOwnerHasNothingByOwnershipOutsideOwnPersonalFolder() throws Exception
   {
      for (String path : new String[]{"/Groups/spaces/team/Documents/doc", "/Users/a___/al___/ali/Private/doc",
         "/Groups/platform/users/Documents/doc", "/", "/doc", "/sites/intranet/doc"})
      {
         assertOwnerHasNothing(defaultAccessManager, "bob", path);
         assertOwnerHasNothing(defaultAccessManager, "john", path);
      }
      // another user's personal folder
      assertOwnerHasNothing(defaultAccessManager, "bob", "/Users/a/Private/doc");
      assertOwnerHasNothing(defaultAccessManager, "john", "/Users/b___/bo___/bob/Private/doc");
   }

   public void testOwnerOutsideOwnFolderHasWhatTheEntriesGiveThem() throws Exception
   {
      AccessControlList acl =
         new AccessControlList("bob", Arrays.asList(new AccessControlEntry("bob", PermissionType.READ)));
      QPath path = path("Groups", "spaces", "team", "Documents", "doc");

      assertTrue(defaultAccessManager.hasPermission(acl, READ, identity("bob"), path));
      assertFalse(defaultAccessManager.hasPermission(acl, new String[]{PermissionType.REMOVE}, identity("bob"), path));
   }

   public void testPathSegmentsAreComparedNeverAStringPrefix() throws Exception
   {
      // /Users/a is no prefix of /Users/a___/...
      assertOwnerHasNothing(defaultAccessManager, "a", "/Users/a___/al___/ali/Private/doc");
      // /Users/b___/bo___/bob is no prefix of bobby's folder
      assertOwnerHasNothing(defaultAccessManager, "bob", "/Users/b___/bo___/bob___/bobby/Private/doc");
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bob___/bobby/Private", "bob"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bobby", "bob"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/aa", "a"));
      assertTrue(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bob", "bob"));
      assertTrue(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bob/Private", "bob"));
   }

   public void testSameNameSiblingOrPrefixedSegmentIsNotTheOwnFolder() throws Exception
   {
      QPath sibling =
         QPath.makeChildPath(path("Users", "b___", "bo___"), new InternalQName(Constants.NS_DEFAULT_URI, "bob"), 2);
      assertFalse(defaultAccessManager.isInOwnPersonalFolder(sibling, "bob"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bob[2]/Private", "bob"));

      QPath prefixed =
         QPath.makeChildPath(Constants.ROOT_PATH, new InternalQName(Constants.NS_EXO_URI, "Users"));
      prefixed = QPath.makeChildPath(prefixed, new InternalQName(Constants.NS_DEFAULT_URI, "a"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder(prefixed, "a"));
   }

   public void testOnlyTheConfiguredFormIsAccepted() throws Exception
   {
      // readable distribution (default): a user named after a level folder owns nothing below it
      assertOwnerHasNothing(defaultAccessManager, "j___", "/Users/j___/jo___/joe/Private/doc");
      assertOwnerHasNothing(defaultAccessManager, "jo___", "/Users/j___/jo___/joe/Private/doc");
      assertOwnerHasNothing(defaultAccessManager, "bob", "/Users/bob/Private/doc");
      assertEquals("/Users/j___/j____/j_____/j___", defaultAccessManager.getPersonalFolderPath("j___"));

      // old distribution
      AccessManager oldDistribution = accessManager(null, "true");
      assertOwnerHasAll(oldDistribution, "bob", "/Users/bob/Private/doc");
      assertOwnerHasNothing(oldDistribution, "bob", "/Users/b___/bo___/bob/Private/doc");
      assertOwnerHasNothing(oldDistribution, "bob", "/Users/bobby/Private/doc");
      assertEquals("/Users/bob", oldDistribution.getPersonalFolderPath("bob"));

      // another users' home
      AccessManager otherHome = accessManager("/Home", null);
      assertOwnerHasNothing(otherHome, "bob", "/Users/b___/bo___/bob/Private/doc");
      assertOwnerHasAll(otherHome, "bob", "/Home/b___/bo___/bob/Private/doc");
      assertEquals("/Home", otherHome.getUsersHome());

      // a trailing slash names the same home
      assertOwnerHasAll(accessManager("/Home/", null), "bob", "/Home/b___/bo___/bob/Private/doc");
   }

   public void testUnresolvableUsersHomeGrantsNoOwnershipAnywhere() throws Exception
   {
      for (String usersHome : new String[]{"Users", "", "/Users//x", "/exo:Users", "/Users[2]"})
      {
         AccessManager accessManager = accessManager(usersHome, null);
         assertNull(usersHome, accessManager.getPersonalFolderPath("bob"));
         assertOwnerHasNothing(accessManager, "bob", "/Users/b___/bo___/bob/Private/doc");
      }
   }

   public void testUserIdIsComparedCaseSensitively() throws Exception
   {
      // the list's owner typed in another case
      AccessControlList acl = new AccessControlList("bob", Collections.<AccessControlEntry> emptyList());
      assertFalse(defaultAccessManager.hasPermission(acl, ALL, identity("BOB"), path("Users", "B___", "BO___", "BOB")));
      // the folder of a user id in another case
      assertOwnerHasNothing(defaultAccessManager, "Bob", "/Users/b___/bo___/bob/Private/doc");
      assertOwnerHasAll(defaultAccessManager, "Bob", "/Users/B___/Bo___/Bob/Private/doc");
   }

   public void testNodeAnotherUserCreatedInMyFolderGivesThemNothing() throws Exception
   {
      assertOwnerHasNothing(defaultAccessManager, "alice", "/Users/b___/bo___/bob/Public/doc");
   }

   public void testMissingPathOrUserGrantsNoOwnership() throws Exception
   {
      AccessControlList acl = new AccessControlList("bob", Collections.<AccessControlEntry> emptyList());
      assertFalse(defaultAccessManager.hasPermission(acl, ALL, identity("bob")));
      assertFalse(defaultAccessManager.hasPermission(acl, PermissionType.READ, identity("bob")));
      assertFalse(defaultAccessManager.hasPermission(acl, ALL, identity("bob"), null));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder((QPath)null, "bob"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder((String)null, "bob"));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/b___/bo___/bob", " "));
      // the folder a blank user id would name
      assertFalse(defaultAccessManager.isInOwnPersonalFolder("/Users/ /doc", " "));
      assertNull(defaultAccessManager.getPersonalFolderPath(" "));
      assertFalse(defaultAccessManager.isInOwnPersonalFolder(path("Users", "b___", "bo___", "bob"), null));
      assertNull(defaultAccessManager.getPersonalFolderPath(""));
   }

   public void testStringPermissionOverloadCarriesThePath() throws Exception
   {
      AccessControlList acl = new AccessControlList("bob", Collections.<AccessControlEntry> emptyList());
      assertTrue(defaultAccessManager.hasPermission(acl, PermissionType.READ + "," + PermissionType.REMOVE,
         identity("bob"), path("Users", "b___", "bo___", "bob", "Private")));
      assertFalse(defaultAccessManager.hasPermission(acl, PermissionType.READ, identity("bob"),
         path("Groups", "spaces", "team")));
   }

   public void testSystemAndAnonymousAreUnchanged() throws Exception
   {
      AccessControlList acl =
         new AccessControlList("bob", Arrays.asList(new AccessControlEntry(IdentityConstants.ANY, PermissionType.READ)));
      assertTrue(defaultAccessManager.hasPermission(acl, ALL, identity(IdentityConstants.SYSTEM)));
      assertTrue(defaultAccessManager.hasPermission(acl, READ, identity(IdentityConstants.ANONIM)));
      assertFalse(defaultAccessManager.hasPermission(acl, new String[]{PermissionType.REMOVE},
         identity(IdentityConstants.ANONIM)));
   }

   private static void assertOwnerHasAll(AccessManager accessManager, String owner, String path) throws Exception
   {
      AccessControlList acl = new AccessControlList(owner, Collections.<AccessControlEntry> emptyList());
      assertTrue(owner + " in " + path, accessManager.hasPermission(acl, ALL, identity(owner), path(path)));
      assertTrue(owner + " in " + path, accessManager.isInOwnPersonalFolder(path, owner));
   }

   private static void assertOwnerHasNothing(AccessManager accessManager, String owner, String path) throws Exception
   {
      AccessControlList acl = new AccessControlList(owner, Collections.<AccessControlEntry> emptyList());
      for (String permission : ALL)
      {
         assertFalse(owner + " " + permission + " in " + path,
            accessManager.hasPermission(acl, new String[]{permission}, identity(owner), path(path)));
      }
      assertFalse(owner + " in " + path, accessManager.isInOwnPersonalFolder(path, owner));
   }

   private static AccessManager accessManager(String usersHome, String oldUserDistribution) throws Exception
   {
      WorkspaceEntry workspace = new WorkspaceEntry();
      workspace.setName("ws");
      if (usersHome != null || oldUserDistribution != null)
      {
         AccessManagerEntry entry = new AccessManagerEntry();
         if (usersHome != null)
         {
            entry.putParameterValue(AccessManager.USERS_HOME_PARAMETER, usersHome);
         }
         if (oldUserDistribution != null)
         {
            entry.putParameterValue(AccessManager.OLD_USER_DISTRIBUTION_PARAMETER, oldUserDistribution);
         }
         workspace.setAccessManager(entry);
      }
      return new DefaultAccessManagerImpl(null, workspace);
   }

   private static Identity identity(String userId)
   {
      return new Identity(userId);
   }

   private static QPath path(String path)
   {
      String relativePath = path.substring(1);
      return relativePath.isEmpty() ? Constants.ROOT_PATH : path(relativePath.split("/"));
   }

   private static QPath path(String... names)
   {
      QPathEntry[] entries = new QPathEntry[names.length + 1];
      entries[0] = Constants.ROOT_PATH.getEntries()[0];
      for (int i = 0; i < names.length; i++)
      {
         entries[i + 1] = new QPathEntry(Constants.NS_DEFAULT_URI, names[i], 1);
      }
      return new QPath(entries);
   }
}
