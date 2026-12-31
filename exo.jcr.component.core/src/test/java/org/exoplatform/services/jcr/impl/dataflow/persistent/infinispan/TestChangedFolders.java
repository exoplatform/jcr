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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.exoplatform.services.jcr.access.AccessControlList;
import org.exoplatform.services.jcr.dataflow.persistent.PersistedNodeData;
import org.exoplatform.services.jcr.datamodel.InternalQName;
import org.exoplatform.services.jcr.datamodel.NodeData;
import org.exoplatform.services.jcr.datamodel.QPath;
import org.exoplatform.services.jcr.datamodel.QPathEntry;
import org.exoplatform.services.jcr.impl.Constants;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.CacheChangedACLs.ChangedACL;
import org.exoplatform.services.jcr.impl.dataflow.persistent.infinispan.ChangedFolders.Access;
import org.junit.After;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The marks of the nodes whose own owner or permission entries change, and the pass that lifts them.
 */
public class TestChangedFolders
{
   private static final long NEVER = Long.MAX_VALUE / 1000000;

   private final AtomicInteger removals = new AtomicInteger();

   private ChangedFolders folders = new ChangedFolders("test", NEVER, removals::incrementAndGet);

   @After
   public void stop()
   {
      folders.stop();
   }

   /**
    * A mark covers the nodes below that do not have the changed part of their own, and the node itself.
    */
   @Test
   public void testNodesAMarkCovers()
   {
      NodeData folder = node(root(), "folder", Constants.EXO_PRIVILEGEABLE);
      NodeData own = node(folder, "own", Constants.EXO_PRIVILEGEABLE);
      List<NodeData> all = Arrays.asList(root(), folder, own, node(own, "ownChild"), node(folder, "owneable",
         Constants.EXO_OWNEABLE), node(root(), "folderOfAnotherName"));
      assertChanged(all, false, false, false, false, false, false);

      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), false, true)));
      assertChanged(all, false, true, false, true, true, false);

      // the owner too, the change of the permission entries stays
      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), true, false)));
      assertChanged(all, false, true, true, true, true, false);

      // the other way round, on another folder
      NodeData other = node(root(), "other", Constants.EXO_PRIVILEGEABLE);
      List<NodeData> below = Arrays.asList(node(other, "otherOwn", Constants.EXO_PRIVILEGEABLE), node(other,
         "otherOwneable", Constants.EXO_OWNEABLE));
      folders.mark(Collections.singletonList(new ChangedACL("other", path(other), true, false)));
      assertChanged(below, true, false);
      folders.mark(Collections.singletonList(new ChangedACL("other", path(other), false, true)));
      assertChanged(below, true, true);
   }

   /**
    * The path of an item saved lately gives no identifier: the names tell the nodes above it.
    */
   @Test
   public void testNodeWhosePathHasNoIdentifier()
   {
      NodeData folder = node(root(), "folder");
      QPath folderPath = QPath.makeChildPath(root().getQPath(), new InternalQName(null, "folder"));
      NodeData file = node("file", QPath.makeChildPath(folderPath, new InternalQName(null, "file")));
      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), false, true)));

      assertTrue(folders.isChanged(file));
      assertFalse(folders.isChanged(node("other", QPath.makeChildPath(root().getQPath(), new InternalQName(null,
         "other")))));
   }

   /**
    * The pass leaves the marks newer than a read in progress, and lifts them once it has ended.
    */
   @Test
   public void testMarkStaysUntilTheReadsBegunBeforeItEnd()
   {
      NodeData folder = node(root(), "folder");
      Access before = folders.start();
      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), false, true)));
      Access after = folders.start();

      folders.clean(0);
      assertTrue("A read begun before the mark is in progress", folders.isChanged(folder));
      assertEquals("Removals from the cache", 0, removals.get());

      folders.end(before);
      folders.clean(0);
      assertFalse("The read begun after the mark does not hold it", folders.isChanged(folder));
      assertEquals("Removals from the cache", 1, removals.get());
      folders.end(after);
   }

   /**
    * A mark set again while the pass removes the entries stays.
    */
   @Test
   public void testMarkSetDuringAPassStays()
   {
      folders.stop();
      NodeData folder = node(root(), "folder");
      List<ChangedACL> change = Collections.singletonList(new ChangedACL("folder", path(folder), false, true));
      folders = new ChangedFolders("test", NEVER, () -> {
         if (removals.incrementAndGet() == 1)
         {
            folders.mark(change);
         }
      });
      folders.mark(change);

      folders.clean(0);
      assertTrue("Marked during the pass", folders.isChanged(folder));
      folders.clean(0);
      assertFalse(folders.isChanged(folder));
   }

   /**
    * The pass leaves the marks younger than their least life.
    */
   @Test
   public void testMarkStaysDuringItsLeastLife()
   {
      NodeData folder = node(root(), "folder");
      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), false, true)));

      folders.clean(NEVER);
      assertTrue(folders.isChanged(folder));
      assertEquals("Removals from the cache", 0, removals.get());
   }

   /**
    * The pass runs by itself, again after a failure, and once for all the marks.
    */
   @Test
   public void testPassInTheBackground() throws Exception
   {
      folders.stop();
      folders = new ChangedFolders("test", 100, () -> {
         if (removals.incrementAndGet() == 1)
         {
            throw new IllegalStateException("A failure of the first removal");
         }
      });
      NodeData folder = node(root(), "folder");
      NodeData other = node(root(), "other");
      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), false, true)));
      folders.mark(Collections.singletonList(new ChangedACL("other", path(other), false, true)));

      for (int i = 0; i < 200 && (folders.isChanged(folder) || folders.isChanged(other)); i++)
      {
         Thread.sleep(50);
      }
      assertFalse(folders.isChanged(folder));
      assertFalse(folders.isChanged(other));
      assertEquals("Removals from the cache", 2, removals.get());
   }

   /**
    * A save gets the changes marked since it started, of the nodes above the ones it saves.
    */
   @Test
   public void testChangesSinceASaveStarted()
   {
      NodeData folder = node(root(), "folder");
      NodeData other = node(root(), "other");
      ChangedACL before = new ChangedACL("folder", path(folder), true, false);
      ChangedACL after = new ChangedACL("other", path(other), false, true);
      folders.mark(Collections.singletonList(before));
      Access save = folders.start();
      folders.mark(Collections.singletonList(after));

      assertEquals(Collections.emptyList(), folders.getChangesSince(save, node(folder, "file")));
      assertEquals(Collections.singletonList(new ChangedACL("other", path(other), false, true, true)),
         folders.getChangesSince(save, node(other, "file")));
      folders.end(save);
   }

   /**
    * A change sent again while its mark lives makes the mark live longer, and is not a new change for the saves begun
    * since the first time. Another part of the node, a new change, or a change whose mark is lifted already is one.
    */
   @Test
   public void testChangeSentAgain()
   {
      NodeData folder = node(root(), "folder");
      NodeData file = node(folder, "file");
      List<ChangedACL> change = Collections.singletonList(new ChangedACL("folder", path(folder), false, true));
      List<ChangedACL> again = Collections.singletonList(new ChangedACL("folder", path(folder), false, true, true));
      Access before = folders.start();
      folders.mark(change);
      Access save = folders.start();
      folders.mark(again);
      assertEquals("Begun before the change", again, folders.getChangesSince(before, file));
      assertEquals("Begun after the change", Collections.emptyList(), folders.getChangesSince(save, file));
      folders.end(before);
      folders.clean(0);
      assertTrue("A save begun before the change was sent again is in progress", folders.isChanged(file));

      folders.mark(Collections.singletonList(new ChangedACL("folder", path(folder), true, false, true)));
      assertEquals("The owner too", Collections.singletonList(new ChangedACL("folder", path(folder), true, true, true)),
         folders.getChangesSince(save, file));
      Access next = folders.start();
      folders.mark(change);
      assertEquals("A new change", 1, folders.getChangesSince(next, file).size());

      folders.end(save);
      folders.end(next);
      folders.clean(0);
      assertFalse(folders.isChanged(file));
      Access last = folders.start();
      folders.mark(again);
      assertEquals("The former mark is lifted", again, folders.getChangesSince(last, file));
      folders.end(last);
   }

   private void assertChanged(List<NodeData> nodes, boolean... expected)
   {
      for (int i = 0; i < expected.length; i++)
      {
         assertEquals(nodes.get(i).getIdentifier(), expected[i], folders.isChanged(nodes.get(i)));
      }
   }

   private static String path(NodeData node)
   {
      return node.getQPath().getAsString();
   }

   private static NodeData root()
   {
      return node(Constants.ROOT_UUID, new QPath(new QPathEntry[]{new QPathEntry("", "", 1, Constants.ROOT_UUID)}),
         Constants.EXO_OWNEABLE, Constants.EXO_PRIVILEGEABLE);
   }

   private static NodeData node(NodeData parent, String id, InternalQName... mixins)
   {
      return node(id, QPath.makeChildPath(parent.getQPath(), new InternalQName(null, id), 1, id), mixins);
   }

   private static NodeData node(String id, QPath path, InternalQName... mixins)
   {
      return new PersistedNodeData(id, path, null, 1, 0, Constants.NT_UNSTRUCTURED, mixins, new AccessControlList());
   }
}
