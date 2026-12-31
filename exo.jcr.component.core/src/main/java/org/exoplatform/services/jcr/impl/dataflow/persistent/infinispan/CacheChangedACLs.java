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

import org.exoplatform.services.jcr.infinispan.CacheKey;

import java.io.IOException;
import java.io.ObjectInput;
import java.io.ObjectOutput;
import java.util.ArrayList;
import java.util.List;

/**
 * The key of the entry a save puts in the workspace cache to tell every server the nodes whose own owner or own
 * permission entries it adds, changes or removes. The key holds everything: it is all another server receives when the
 * cache is an invalidated one.
 */
public class CacheChangedACLs extends CacheKey
{
   /**
    * Whether the save added the nodes: no other node held by a cache inherits from them.
    */
   private boolean added;

   private transient List<ChangedACL> changes;

   public CacheChangedACLs()
   {
      super();
   }

   CacheChangedACLs(String ownerId, boolean added, List<ChangedACL> changes)
   {
      super(ownerId, (added ? "added " : "changed ") + changes);
      this.added = added;
      this.changes = changes;
   }

   boolean isAdded()
   {
      return added;
   }

   List<ChangedACL> getChanges()
   {
      return changes;
   }

   /**
    * {@inheritDoc}
    */
   @Override
   public void writeExternal(ObjectOutput out) throws IOException
   {
      super.writeExternal(out);
      out.writeBoolean(added);
      out.writeInt(changes.size());
      for (ChangedACL change : changes)
      {
         out.writeObject(change.id());
         out.writeObject(change.path());
         out.writeBoolean(change.owner());
         out.writeBoolean(change.permissions());
         out.writeBoolean(change.repeated());
      }
   }

   /**
    * {@inheritDoc}
    */
   @Override
   public void readExternal(ObjectInput in) throws IOException, ClassNotFoundException
   {
      super.readExternal(in);
      added = in.readBoolean();
      int size = in.readInt();
      changes = new ArrayList<ChangedACL>(size);
      for (int i = 0; i < size; i++)
      {
         changes.add(new ChangedACL((String)in.readObject(), (String)in.readObject(), in.readBoolean(),
            in.readBoolean(), in.readBoolean()));
      }
   }

   /**
    * A node whose own owner or own permission entries a save adds, changes or removes.
    *
    * @param path the path of the node, null for a node the save adds
    * @param repeated whether it is the change of another save, which this one sends again
    */
   record ChangedACL(String id, String path, boolean owner, boolean permissions, boolean repeated)
   {
      ChangedACL(String id, String path, boolean owner, boolean permissions)
      {
         this(id, path, owner, permissions, false);
      }
   }
}
