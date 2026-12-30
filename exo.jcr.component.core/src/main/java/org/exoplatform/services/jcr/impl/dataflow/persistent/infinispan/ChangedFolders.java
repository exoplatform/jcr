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
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.CacheChangedACLs.ChangedACL;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The nodes whose own owner or permission entries changed lately, each one with a mark.
 * <p>
 * While its mark lives, the node and the ones below which do not have the changed part of their own count as missing
 * from the cache of the workspace, and are not put in it. A pass in the background removes the entries of all
 * of them at once, then lifts the marks. It leaves a mark for a later pass until every read of the storage, and every
 * save, begun before the mark has ended: none of them can put in the cache an access list from before the change.
 */
final class ChangedFolders
{
   private static final Log LOG = ExoLogger.getLogger(ChangedFolders.class);

   /**
    * The marks by the identifier of their node, and by its path since the path of a node saved lately gives no
    * identifier.
    */
   private final Map<String, Mark> marks = new ConcurrentHashMap<String, Mark>();

   private final Set<Access> accesses = new HashSet<Access>();

   /**
    * The least time a mark lives, and the time between two passes, in milliseconds
    */
   private final long markLife;

   private final Runnable entriesRemoval;

   private final ScheduledThreadPoolExecutor executor;

   private long lastMark;

   private boolean scheduled;

   /**
    * @param name the name of the cache
    * @param markLife the least time a mark lives, in milliseconds
    * @param entriesRemoval removes from the cache the nodes {@link #isChanged(NodeData)} tells
    */
   ChangedFolders(String name, long markLife, Runnable entriesRemoval)
   {
      this.markLife = markLife;
      this.entriesRemoval = entriesRemoval;
      this.executor = new ScheduledThreadPoolExecutor(1, task -> {
         Thread thread = new Thread(task, "ChangedFolders-" + name);
         thread.setDaemon(true);
         return thread;
      });
      // no thread is kept while there is no mark
      executor.setKeepAliveTime(markLife, TimeUnit.MILLISECONDS);
      executor.allowCoreThreadTimeOut(true);
      executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
   }

   /**
    * Registers a read of the storage or a save that starts. It must be ended.
    */
   synchronized Access start()
   {
      Access access = new Access(lastMark);
      accesses.add(access);
      return access;
   }

   synchronized void end(Access access)
   {
      accesses.remove(access);
   }

   /**
    * Marks nodes, again for the ones which have a mark already. The mark of a change sent again lives longer, it is not
    * a new one for the saves in progress.
    */
   synchronized void mark(Collection<ChangedACL> changes)
   {
      lastMark++;
      for (ChangedACL change : changes)
      {
         marks.merge(change.id(), new Mark(change, lastMark), Mark::addTo);
         marks.merge(change.path(), new Mark(change, lastMark), Mark::addTo);
      }
      schedule();
   }

   private void schedule()
   {
      if (!scheduled && !marks.isEmpty() && !executor.isShutdown())
      {
         scheduled = true;
         executor.schedule(this::runPass, markLife, TimeUnit.MILLISECONDS);
      }
   }

   private void runPass()
   {
      try
      {
         clean(markLife);
      }
      catch (RuntimeException e)
      {
         LOG.warn("The cached items below the nodes whose permissions changed could not be removed, they are still read"
            + " from the storage", e);
      }
      finally
      {
         synchronized (this)
         {
            scheduled = false;
            schedule();
         }
      }
   }

   /**
    * Removes from the cache the entries of the marked nodes, and of the ones below, then lifts the marks that no read
    * nor save in progress is older than.
    *
    * @param minLife the least age of the marks to lift, in milliseconds
    */
   void clean(long minLife)
   {
      Map<String, Mark> oldMarks = new HashMap<String, Mark>();
      synchronized (this)
      {
         long oldestStart = accesses.stream().mapToLong(access -> access.lastMark).min().orElse(lastMark);
         long now = System.nanoTime();
         marks.forEach((key, mark) -> {
            if (mark.number <= oldestStart && now - mark.time >= TimeUnit.MILLISECONDS.toNanos(minLife))
            {
               oldMarks.put(key, mark);
            }
         });
      }
      if (!oldMarks.isEmpty())
      {
         entriesRemoval.run();
         // a node marked again meanwhile keeps its new mark
         oldMarks.forEach(marks::remove);
      }
   }

   /**
    * Whether the access list of a node, as the cache or a read of the storage gives it, may be from before a change.
    */
   boolean isChanged(NodeData node)
   {
      return !getMarks(node).isEmpty();
   }

   /**
    * Gives the changes, first marked since a save started, of a node it saved or of the ones this node inherits from.
    * The save sends them again. A save that started after the first mark has nothing to send again: it found the changed
    * nodes marked.
    */
   List<ChangedACL> getChangesSince(Access access, NodeData node)
   {
      List<ChangedACL> changes = new ArrayList<ChangedACL>();
      for (Mark mark : getMarks(node))
      {
         if (mark.firstNumber > access.lastMark)
         {
            ChangedACL change = mark.change;
            changes.add(new ChangedACL(change.id(), change.path(), change.owner(), change.permissions(), true));
         }
      }
      return changes;
   }

   private List<Mark> getMarks(NodeData node)
   {
      if (marks.isEmpty())
      {
         return Collections.emptyList();
      }
      List<Mark> found = new ArrayList<Mark>();
      QPathEntry[] entries = node.getQPath().getEntries();
      for (int i = entries.length - 1; i >= 0; i--)
      {
         boolean itself = i == entries.length - 1;
         String id = itself ? node.getIdentifier() : entries[i].getId();
         Mark mark = marks.get(id != null ? id : new QPath(Arrays.copyOf(entries, i + 1)).getAsString());
         if (mark != null && (itself || mark.isInheritedBy(node)))
         {
            found.add(mark);
         }
      }
      return found;
   }

   synchronized void stop()
   {
      executor.shutdownNow();
   }

   /**
    * A read of the storage or a save in progress.
    */
   static final class Access
   {
      /**
       * The number of the last mark when it started.
       */
      private final long lastMark;

      private Access(long lastMark)
      {
         this.lastMark = lastMark;
      }
   }

   private static final class Mark
   {
      private final ChangedACL change;

      /**
       * The number of the last change, sent again or not: the pass waits for the reads and saves begun before it.
       */
      private final long number;

      /**
       * The number of the last change that was a new one here: the saves begun before it send it again.
       */
      private final long firstNumber;

      private final long time = System.nanoTime();

      private Mark(ChangedACL change, long number)
      {
         this(change, number, number);
      }

      private Mark(ChangedACL change, long number, long firstNumber)
      {
         this.change = change;
         this.number = number;
         this.firstNumber = firstNumber;
      }

      /**
       * Gives this new mark with what the former one of the node tells.
       */
      private static Mark addTo(Mark former, Mark mark)
      {
         ChangedACL change = mark.change;
         boolean known = change.repeated() && (former.change.owner() || !change.owner())
            && (former.change.permissions() || !change.permissions());
         return new Mark(new ChangedACL(change.id(), change.path(), change.owner() || former.change.owner(),
            change.permissions() || former.change.permissions()), mark.number, known ? former.firstNumber : mark.number);
      }

      private boolean isInheritedBy(NodeData node)
      {
         return change.owner() && !ISPNCacheWorkspaceStorageCache.hasMixin(node, Constants.EXO_OWNEABLE)
            || change.permissions() && !ISPNCacheWorkspaceStorageCache.hasMixin(node, Constants.EXO_PRIVILEGEABLE);
      }
   }
}
