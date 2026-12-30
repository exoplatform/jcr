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
package org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan;

import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.NullItemData;
import org.exoplatform.services.jcr.infinispan.CacheKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The nodes held by the cache of a workspace, grouped by the identifier of their parent.
 * <p>
 * The cache is read once, when the children of a first node are asked, and the nodes it held at that time answer
 * every request that follows. An instance serves one operation, on one thread.
 */
final class CachedNodesByParent
{
   private final String ownerId;

   private final Supplier<? extends Iterable<Entry<CacheKey, Object>>> cachedEntries;

   private Map<String, List<NodeData>> childNodes;

   /**
    * @param ownerId the owner of the keys of the nodes of the workspace
    * @param cachedEntries gives the entries of the cache, called at most once
    */
   CachedNodesByParent(String ownerId, Supplier<? extends Iterable<Entry<CacheKey, Object>>> cachedEntries)
   {
      this.ownerId = ownerId;
      this.cachedEntries = cachedEntries;
   }

   /**
    * Gives the children of a node held by the cache, reading the cache first when it is not read yet.
    *
    * @param parentId the identifier of the node
    * @return the cached nodes having the node as parent, none when the cache holds none
    */
   List<NodeData> getChildNodes(String parentId)
   {
      if (childNodes == null)
      {
         childNodes = groupByParent(cachedEntries.get());
      }
      List<NodeData> childs = childNodes.get(parentId);
      return childs == null ? Collections.<NodeData> emptyList() : childs;
   }

   private Map<String, List<NodeData>> groupByParent(Iterable<Entry<CacheKey, Object>> entries)
   {
      Map<String, List<NodeData>> byParent = new HashMap<String, List<NodeData>>();
      for (Entry<CacheKey, Object> entry : entries)
      {
         Object value = entry.getValue();
         if (entry.getKey() instanceof CacheId && Objects.equals(ownerId, entry.getKey().getOwnerId())
            && value instanceof NodeData && !(value instanceof NullItemData))
         {
            NodeData node = (NodeData)value;
            String parentId = node.getParentIdentifier();
            if (parentId != null)
            {
               List<NodeData> childs = byParent.get(parentId);
               if (childs == null)
               {
                  childs = new ArrayList<NodeData>();
                  byParent.put(parentId, childs);
               }
               childs.add(node);
            }
         }
      }
      return byParent;
   }
}
