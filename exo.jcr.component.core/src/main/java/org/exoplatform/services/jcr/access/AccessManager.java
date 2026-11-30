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
package org.exoplatform.services.jcr.access;

import org.exoplatform.services.ext.action.InvocationContext;
import org.exoplatform.services.jcr.config.RepositoryEntry;
import org.exoplatform.services.jcr.config.SimpleParameterEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;
import org.exoplatform.services.security.Identity;
import org.exoplatform.services.security.IdentityConstants;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.jcr.RepositoryException;

/**
 * Created by The eXo Platform SAS<br>
 *
 * The AccessManager can be queried to determine whether permission is granted
 * to perform a specific action on a specific item.
 * 
 * @author Gennady Azarenkov
 * @version $Id: AccessManager.java 14518 2008-05-20 13:27:19Z ksm $
 * @LevelAPI Experimental
 */

public abstract class AccessManager
{

   /**
    * Parameter of the access-manager element naming the path of the users'
    * home: the folder under which each user's personal folder is built.
    */
   public static final String USERS_HOME_PARAMETER = "users-home";

   /**
    * Parameter of the access-manager element telling that each user's personal
    * folder is built directly under the users' home, with no distribution
    * levels.
    */
   public static final String OLD_USER_DISTRIBUTION_PARAMETER = "old-user-distribution";

   /**
    * Users' home used when the access-manager element names none.
    */
   public static final String DEFAULT_USERS_HOME = "/Users";

   protected static final Log LOG = ExoLogger.getLogger("exo.jcr.component.core.AccessManager");

   /**
    * Suffix of a distribution level folder, as the readable data distribution
    * builds it.
    */
   private static final String DISTRIBUTION_LEVEL_SUFFIX = "___";

   /**
    * Maximum number of distribution level folders above a personal folder, as
    * the readable data distribution builds them.
    */
   private static final int DISTRIBUTION_LEVELS = 3;

   protected final Map<String, String> parameters;

   private static ThreadLocal<InvocationContext> contextHolder = new ThreadLocal<InvocationContext>();

   private final String usersHome;

   private final List<String> usersHomeSegments;

   private final boolean oldUserDistribution;

   protected AccessManager(RepositoryEntry config, WorkspaceEntry wsConfig) throws RepositoryException
   {

      this.parameters = new HashMap<String, String>();
      if (wsConfig != null && wsConfig.getAccessManager() != null)
      {
         Collection<SimpleParameterEntry> paramList = wsConfig.getAccessManager().getParameters();
         for (SimpleParameterEntry param : paramList)
            parameters.put(param.getName(), param.getValue());
      }
      String configuredUsersHome = parameters.get(USERS_HOME_PARAMETER);
      this.usersHome = configuredUsersHome == null ? DEFAULT_USERS_HOME : configuredUsersHome.trim();
      this.oldUserDistribution = Boolean.parseBoolean(parameters.get(OLD_USER_DISTRIBUTION_PARAMETER));
      this.usersHomeSegments = parseUsersHome(this.usersHome);
      if (this.usersHomeSegments == null)
      {
         LOG.error("The users home '{}' of the access manager of workspace '{}' is not an absolute path of unprefixed"
            + " names: ownership grants no right, in a personal folder included", this.usersHome,
            wsConfig == null ? null : wsConfig.getName());
      }
   }

   /**
    * @return the users' home this access manager builds personal folders under,
    *         as configured by its {@value #USERS_HOME_PARAMETER} parameter
    */
   public String getUsersHome()
   {
      return usersHome;
   }

   /**
    * @return whether personal folders are built directly under the users' home
    *         ({@value #OLD_USER_DISTRIBUTION_PARAMETER} parameter set to true),
    *         rather than below distribution level folders
    */
   public boolean isOldUserDistribution()
   {
      return oldUserDistribution;
   }

   /**
    * Builds the path of a user's personal folder in the one form this access
    * manager is configured with: {@code <users home>/<user>} with the old user
    * distribution, else {@code <users home>/<levels>/<user>}, where the levels
    * are the first one, two and three characters of the user id, each followed
    * by {@value #DISTRIBUTION_LEVEL_SUFFIX}, as many as the id has characters
    * minus one, up to three ({@code /Users/b___/bo___/bob}).
    *
    * @param userId
    *          user id, compared case-sensitively
    * @return the absolute path of the user's personal folder, or null when the
    *         user id is blank or the users' home is not resolvable
    */
   public String getPersonalFolderPath(String userId)
   {
      List<String> segments = personalFolderSegments(userId);
      if (segments == null)
      {
         return null;
      }
      StringBuilder path = new StringBuilder();
      for (String segment : segments)
      {
         path.append('/').append(segment);
      }
      return path.toString();
   }

   /**
    * Tells whether a path is the user's own personal folder, or lies below it,
    * comparing path segments, never a string prefix: {@code /Users/a___/al} is
    * not below {@code /Users/a}. The test reads only the path and the user id.
    *
    * @param path
    *          absolute path, as {@link javax.jcr.Item#getPath()} returns it
    * @param userId
    *          user id, compared case-sensitively
    * @return false when the path or the user id is missing, or when the users'
    *         home is not resolvable
    */
   public boolean isInOwnPersonalFolder(String path, String userId)
   {
      String folderPath = getPersonalFolderPath(userId);
      if (path == null || folderPath == null)
      {
         return false;
      }
      return path.equals(folderPath) || path.startsWith(folderPath + "/");
   }

   /**
    * Tells whether an internal path is the user's own personal folder, or lies
    * below it, comparing path segments: each segment of the folder must be a
    * name of the default namespace, with no same-name sibling index, equal to
    * the path's segment at the same depth.
    *
    * @param path
    *          internal path
    * @param userId
    *          user id, compared case-sensitively
    * @return false when the path or the user id is missing, or when the users'
    *         home is not resolvable
    */
   public boolean isInOwnPersonalFolder(QPath path, String userId)
   {
      List<String> segments = personalFolderSegments(userId);
      if (path == null || segments == null)
      {
         return false;
      }
      QPathEntry[] entries = path.getEntries();
      // entries[0] is the root
      if (entries.length - 1 < segments.size())
      {
         return false;
      }
      for (int i = 0; i < segments.size(); i++)
      {
         QPathEntry entry = entries[i + 1];
         if (!Constants.NS_DEFAULT_URI.equals(entry.getNamespace()) || entry.getIndex() > 1
            || !segments.get(i).equals(entry.getName()))
         {
            return false;
         }
      }
      return true;
   }

   protected final InvocationContext context()
   {
      return contextHolder.get();
   }

   public final void setContext(InvocationContext context)
   {
      contextHolder.set(context);
   }

   /**
    * Has permission, from the access list's entries only: with no path, the
    * list's owner gets nothing by ownership.
    *
    * @param acl
    *          access control list
    * @param permission
    *          permission
    * @param user
    *          user Identity
    * @return boolean
    * @throws RepositoryException
    * @deprecated use {@link #hasPermission(AccessControlList, String, Identity, QPath)}, which gives the
    *             list's owner every permission in their own personal folder, as the repository's own checks
    *             do; since 7.3.0, not for removal
    */
   @Deprecated(since = "7.3.0", forRemoval = false)
   public final boolean hasPermission(AccessControlList acl, String permission, Identity user)
      throws RepositoryException
   {
      return hasPermission(acl, parseStringPermissions(permission), user, null);
   }

   /**
    * Has permission on the node of a path.
    *
    * @param acl
    *          access control list of the node
    * @param permission
    *          permission
    * @param user
    *          user Identity
    * @param path
    *          path of the node whose access list is checked
    * @return boolean
    * @throws RepositoryException
    * @see #hasPermission(AccessControlList, String[], Identity, QPath)
    */
   public final boolean hasPermission(AccessControlList acl, String permission, Identity user, QPath path)
      throws RepositoryException
   {
      return hasPermission(acl, parseStringPermissions(permission), user, path);
   }

   /**
    * Has permission, from the access list's entries only: with no path, the
    * list's owner gets nothing by ownership.
    *
    * @param acl
    *          access control list
    * @param permission
    *          permissions array
    * @param user
    *          user Identity
    * @return boolean
    * @deprecated use {@link #hasPermission(AccessControlList, String[], Identity, QPath)}, which gives the
    *             list's owner every permission in their own personal folder, as the repository's own checks
    *             do; since 7.3.0, not for removal. The repository's checks no longer call this method: an
    *             access manager configured for a workspace overrides the overload carrying the path instead.
    */
   @Deprecated(since = "7.3.0", forRemoval = false)
   public boolean hasPermission(AccessControlList acl, String[] permission, Identity user)
   {
      return hasPermission(acl, permission, user, null);
   }

   /**
    * Has permission on the node of a path. The list's owner has every
    * permission only when the path is their own personal folder or lies below
    * it ({@link #isInOwnPersonalFolder(QPath, String)}); anywhere else the
    * owner has what the list's entries give them, like any other user.
    *
    * @param acl
    *          access control list of the node
    * @param permission
    *          permissions array
    * @param user
    *          user Identity
    * @param path
    *          path of the node whose access list is checked, null when not
    *          known, which grants nothing by ownership
    * @return boolean
    */
   public boolean hasPermission(AccessControlList acl, String[] permission, Identity user, QPath path)
   {

      String userId = user.getUserId();

      if (userId.equals(IdentityConstants.SYSTEM))
      {
         // SYSTEM has permission everywhere
         return true;
      }
      else if (userId.equals(acl.getOwner()) && isInOwnPersonalFolder(path, userId))
      {
         // Owner of a node of their own personal folder has all privileges
         return true;
      }
      else if (userId.equals(IdentityConstants.ANONIM))
      {
         List<String> anyPermissions = acl.getPermissions(IdentityConstants.ANY);

         if (anyPermissions.size() < permission.length)
            return false;

         for (int i = 0; i < permission.length; i++)
         {
            if (!anyPermissions.contains(permission[i]))
               return false;
         }

         return true;
      }
      else
      {

         if (acl.getPermissionsSize() > 0 && permission.length > 0)
         {
            // check permission to perform all of the listed actions
            for (int i = 0; i < permission.length; i++)
            {
               // check specific actions
               if (!isPermissionMatch(acl.getPermissionsList(), permission[i], user))
                  return false;
            }
            return true;
         }
         return false;

      }
   }

   private static String[] parseStringPermissions(String str) throws RepositoryException
   {
      List<String> permissions = new ArrayList<String>();
      int fromIndex = 0;
      int index;
      do
      {
         index = str.indexOf(',', fromIndex);
         String token = index == -1 ? str.substring(fromIndex) : str.substring(fromIndex, index);
         token = token.trim();
         fromIndex = index + 1;
         if (token.isEmpty())
            continue;
         if (PermissionType.READ.equals(token) || PermissionType.ADD_NODE.equals(token)
            || PermissionType.REMOVE.equals(token) || PermissionType.SET_PROPERTY.equals(token))
         {
            permissions.add(token);
         }
         else
         {
            throw new RepositoryException("Unknown permission entry " + token);
         }
      }
      while (index != -1);
      return permissions.toArray(new String[permissions.size()]);
   }

   /**
    * @return the segments of the user's personal folder path, or null when the
    *         user id is blank or the users' home is not resolvable
    */
   private List<String> personalFolderSegments(String userId)
   {
      if (usersHomeSegments == null || userId == null || userId.isBlank())
      {
         return null;
      }
      List<String> segments = new ArrayList<String>(usersHomeSegments);
      if (!oldUserDistribution)
      {
         // the layout of the readable data distribution (DataDistributionByName)
         for (int i = 0; i < DISTRIBUTION_LEVELS && i < userId.length() - 1; i++)
         {
            segments.add(userId.substring(0, i + 1) + DISTRIBUTION_LEVEL_SUFFIX);
         }
      }
      segments.add(userId);
      return segments;
   }

   /**
    * @return the segments of an absolute path made of unprefixed names, or null
    *         for any other path
    */
   private static List<String> parseUsersHome(String path)
   {
      if (path == null || !path.startsWith("/"))
      {
         return null;
      }
      String relativePath = path.substring(1);
      if (relativePath.endsWith("/"))
      {
         relativePath = relativePath.substring(0, relativePath.length() - 1);
      }
      if (relativePath.isEmpty())
      {
         return Collections.emptyList();
      }
      List<String> segments = new ArrayList<String>();
      for (String segment : relativePath.split("/", -1))
      {
         if (segment.isEmpty() || segment.indexOf(':') >= 0 || segment.indexOf('[') >= 0)
         {
            return null;
         }
         segments.add(segment);
      }
      return segments;
   }

   private boolean isPermissionMatch(List<AccessControlEntry> existedPermission, String testPermission, Identity user)
   {
      for (int i = 0, length = existedPermission.size(); i < length; i++)
      {
         AccessControlEntry ace = existedPermission.get(i);
         // match action
         if (ace.getPermission().equals(testPermission))
         {
            // match any
            if (ace.getIdentity().equals(IdentityConstants.ANY))
               return true;
            else if (ace.getIdentity().indexOf(":") == -1)
            {
               // just user
               if (ace.getIdentity().equals(user.getUserId()))
                  return true;

            }
            else if (user.isMemberOf(ace.getMembershipEntry()))
            {
               return true;
            }
         }
      }
      return false;
   }

}
