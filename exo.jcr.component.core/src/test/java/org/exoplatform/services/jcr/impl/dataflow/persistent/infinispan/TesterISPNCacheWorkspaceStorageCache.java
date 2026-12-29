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
package org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan;

import org.exoplatform.services.jcr.dataflow.persistent.WorkspaceStorageCache;

/**
 * 
 * @author <a href="mailto:azavizionov@exoplatform.com">Alexey Zavizionov</a>
 * @version $Id: TesterISPNCacheWorkspaceStorageCache.java 34360 2009-07-22 23:58:59Z zavizionov $
 *
 */
public class TesterISPNCacheWorkspaceStorageCache
{

   public static void stop(ISPNCacheWorkspaceStorageCache cache)
   {
      cache.cache.stop();
   }

   /**
    * Removes from the memory of this cache the nodes that a change of permissions concerns, without waiting for the
    * pass in the background.
    */
   public static void removeChangedNodes(WorkspaceStorageCache cache)
   {
      ((ISPNCacheWorkspaceStorageCache)cache).changedFolders.clean(0);
   }

   /**
    * Whether the memory of this cache has an item, served or not.
    */
   public static boolean hasInMemory(WorkspaceStorageCache cache, String id)
   {
      return ((ISPNCacheWorkspaceStorageCache)cache).cache.get(new CacheId(null, id)) != null;
   }

}
