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
package org.exoplatform.services.jcr.ext.hierarchy.impl;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.exoplatform.container.xml.InitParams;
import org.exoplatform.container.xml.ObjectParameter;
import org.exoplatform.container.xml.ValueParam;
import org.exoplatform.services.jcr.access.AccessManager;
import org.exoplatform.services.jcr.config.AccessManagerEntry;
import org.exoplatform.services.jcr.config.WorkspaceEntry;
import org.exoplatform.services.jcr.ext.BaseStandaloneTest;
import org.exoplatform.services.jcr.ext.distribution.DataDistributionManager;
import org.exoplatform.services.jcr.ext.hierarchy.impl.HierarchyConfig.JcrPath;
import org.exoplatform.services.jcr.impl.core.access.DefaultAccessManagerImpl;
import org.exoplatform.services.log.Log;

/**
 * The users' homes NodeHierarchyCreatorImpl builds must be those the access
 * manager of their workspace gives ownership in: a mismatch is logged at start
 * (EXO-95007).
 */
public class TestNodeHierarchyCreatorUsersHome extends BaseStandaloneTest
{

   private final List<String> warnings = new ArrayList<>();

   private final Log recordingLog = (Log)Proxy.newProxyInstance(Log.class.getClassLoader(), new Class<?>[]{Log.class},
      (proxy, method, args) -> {
         if ("warn".equals(method.getName()))
         {
            warnings.add(Arrays.deepToString(args));
         }
         return method.getReturnType() == boolean.class ? Boolean.TRUE : null;
      });

   public void testNoWarningWhenTheUsersHomesMatch() throws Exception
   {
      assertFalse(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Users", false, accessManager(null, null)));
      assertFalse(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Users/", false, accessManager(null, null)));
      assertFalse(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Home", true, accessManager("/Home", "true")));
      assertTrue(warnings.isEmpty());
   }

   public void testWarningWhenTheUsersHomeDiffers() throws Exception
   {
      assertTrue(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Home", false, accessManager(null, null)));
      assertWarned("/Home", "/Users");
   }

   public void testWarningWhenTheDistributionDiffers() throws Exception
   {
      assertTrue(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Users", true, accessManager(null, null)));
      assertWarned("/Users", "/Users");
      warnings.clear();
      assertTrue(NodeHierarchyCreatorImpl.warnOnUsersHomeMismatch(recordingLog, "/Users", false,
         accessManager(null, "true")));
      assertWarned("/Users", "/Users");
   }

   /**
    * The check runs at start, against the access manager of the default
    * workspace of the test repository, which configures none: users' homes
    * built with the old distribution do not match it.
    */
   public void testStartWarnsWhenTheHomesDifferFromTheDefaultWorkspaceAccessManager() throws Exception
   {
      creator("true").start();
      assertWarned("/Users", "/Users");
   }

   public void testStartIsSilentWhenTheHomesMatchTheDefaultWorkspaceAccessManager() throws Exception
   {
      creator(null).start();
      assertTrue(warnings.toString(), warnings.isEmpty());
   }

   /**
    * @return a creator whose users' homes are under /Users, its warnings
    *         recorded, its path plugins only those of user homes, so that its
    *         start writes nothing
    */
   private NodeHierarchyCreatorImpl creator(String oldUserDistribution) throws Exception
   {
      InitParams params = new InitParams();
      if (oldUserDistribution != null)
      {
         ValueParam param = new ValueParam();
         param.setName("old-user-distribution");
         param.setValue(oldUserDistribution);
         params.addParameter(param);
      }
      NodeHierarchyCreatorImpl creator =
         new NodeHierarchyCreatorImpl(repositoryService,
            (DataDistributionManager)container.getComponentInstanceOfType(DataDistributionManager.class), params)
         {
            @Override
            Log usersHomeLog()
            {
               return recordingLog;
            }
         };

      JcrPath usersPath = new JcrPath();
      usersPath.setAlias("usersPath");
      usersPath.setPath("/Users");
      HierarchyConfig config = new HierarchyConfig();
      config.setJcrPaths(Arrays.asList(usersPath));
      ObjectParameter paths = new ObjectParameter();
      paths.setName("paths");
      paths.setObject(config);
      InitParams pluginParams = new InitParams();
      pluginParams.addParameter(paths);
      creator.addPlugin(new UserAddPathPlugin(pluginParams));
      return creator;
   }

   private void assertWarned(String usersPath, String accessManagerUsersHome)
   {
      assertEquals(1, warnings.size());
      String arguments = warnings.get(0);
      assertTrue(arguments, arguments.contains(usersPath));
      assertTrue(arguments, arguments.contains(accessManagerUsersHome));
      assertTrue(arguments, arguments.contains(AccessManager.USERS_HOME_PARAMETER));
      assertTrue(arguments, arguments.contains(AccessManager.OLD_USER_DISTRIBUTION_PARAMETER));
   }

   private static AccessManager accessManager(String usersHome, String oldUserDistribution) throws Exception
   {
      WorkspaceEntry workspace = new WorkspaceEntry();
      workspace.setName("ws");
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
      return new DefaultAccessManagerImpl(null, workspace);
   }
}
