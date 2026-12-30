/*
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program. If not, see http://www.gnu.org/licenses/ .
 */
package org.exoplatform.services.jcr.ext.index.persistent.impl;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.zip.ZipFile;

import javax.jcr.RepositoryException;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import org.exoplatform.services.jcr.ext.index.persistent.filter.KeptIndexRecoveryFilter;
import org.exoplatform.services.jcr.impl.core.query.IndexRecovery;
import org.exoplatform.services.jcr.impl.core.query.QueryHandlerContext;
import org.exoplatform.services.jcr.impl.core.query.lucene.IndexInfos;
import org.exoplatform.services.jcr.impl.util.io.DirectoryHelper;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

/**
 * Replaces a search index, before it is opened, by a copy of the cluster
 * coordinator's. The copy is made beside it: the index leaves its place only
 * once a copy that holds every index its list names is there to take it
 */
final class IndexReplacement {

  private static final Log LOG             = ExoLogger.getLogger(IndexReplacement.class);

  static final String      COPY_SUFFIX     = ".index-copy";

  static final String      REPLACED_SUFFIX = ".former-index";

  private IndexReplacement() {
  }

  /**
   * @return true when the directory holds files of a search index, beyond the
   *         marker the indexing service writes
   */
  static boolean holdsAnIndex(File directory) {
    String[] files = directory.list();
    return files != null
        && Arrays.stream(files).anyMatch(name -> !JCRIndexingServiceImpl.WORKSPACE_LAST_OPERATION_FILE_NAME.equals(name));
  }

  /**
   * @param indexes the folder the workspaces' index directories are in
   * @return true when one of them holds an index
   */
  static boolean holdsAnIndexOfAWorkspace(File indexes) {
    File[] directories = indexes.listFiles(File::isDirectory);
    return directories != null && Arrays.stream(directories).anyMatch(IndexReplacement::holdsAnIndex);
  }

  /**
   * @throws IOException or RepositoryException when no complete copy took the
   *           index's place, which the index then keeps
   */
  static void replaceByTheCoordinatorsIndex(QueryHandlerContext context, File directory) throws IOException,
                                                                                         RepositoryException {
    File index = directory.getCanonicalFile();
    File copy = beside(index, COPY_SUFFIX);
    File replaced = beside(index, REPLACED_SUFFIX);
    remove(copy);
    remove(replaced);
    try {
      receive(context, copy);
      move(index, replaced);
      try {
        move(copy, index);
      } catch (IOException e) {
        move(replaced, index);
        throw e;
      }
    } finally {
      // While the index's place is empty the copy stays: a start cut before the
      // index is filled puts it there
      if (holdsAnIndex(index)) {
        removeOrTell(copy);
      }
    }
    removeOrTell(replaced);
  }

  /**
   * Before an index is opened: ends a replacement cut between its two renames,
   * the index's place empty and the former index beside it, with the complete
   * copy when it is still there, then removes what a replacement left beside an
   * index in place
   */
  static void endAnInterruptedReplacement(File directory) {
    try {
      File index = directory.getCanonicalFile();
      File copy = beside(index, COPY_SUFFIX);
      File replaced = beside(index, REPLACED_SUFFIX);
      if (!holdsAnIndex(index) && holdsAnIndex(replaced)) {
        // The former index leaves its place once the copy is complete only
        remove(index);
        move(holdsAnIndex(copy) ? copy : replaced, index);
      }
      if (holdsAnIndex(index)) {
        removeOrTell(copy);
        removeOrTell(replaced);
      }
    } catch (IOException | RuntimeException e) {
      LOG.error("Could not end the replacement of the index {}", directory.getAbsolutePath(), e);
    }
  }

  private static void receive(QueryHandlerContext context, File copy) throws IOException, RepositoryException {
    IndexRecovery indexRecovery = context.getIndexRecovery();
    if (!indexRecovery.checkIndexReady(KeptIndexRecoveryFilter.COORDINATOR_ANSWER_MILLIS)) {
      throw new IOException("The other server's index can't be copied now");
    }
    Files.createDirectories(copy.toPath());
    File archive = new File(copy, "index-copy.zip");
    boolean remoteCalls = context.isEnableRemoteCalls();
    if (remoteCalls) {
      indexRecovery.setIndexOffline();
    }
    try {
      InputStream in = indexRecovery.getIndexFolderInZip();
      try (OutputStream out = new FileOutputStream(archive)) {
        DirectoryHelper.transfer(in, out);
      } finally {
        DirectoryHelper.safeClose(in);
      }
    } finally {
      if (remoteCalls) {
        indexRecovery.setIndexOnline();
      }
    }
    // A transfer cut short ends like a whole one: opening the archive reads the
    // directory at its end, which a cut one lacks
    new ZipFile(archive).close();
    DirectoryHelper.uncompressDirectory(archive, copy);
    Files.delete(archive.toPath());
    checkWhole(copy);
  }

  /**
   * The coordinator packs an index that is in use: the archive may be whole and
   * lack an index its list names, or hold its folder without the index
   */
  private static void checkWhole(File copy) throws IOException {
    if (!new File(copy, IndexInfos.DEFALUT_NAME).isFile()) {
      throw new IOException("The copy has no list of indexes");
    }
    IndexInfos names = new IndexInfos(IndexInfos.DEFALUT_NAME);
    try (Directory directory = FSDirectory.open(copy)) {
      names.setDirectory(directory);
      names.read();
    }
    for (String name : names.getNames()) {
      // A folder without an index would be opened as a new, empty one
      try (Directory index = FSDirectory.open(new File(copy, name))) {
        if (!IndexReader.indexExists(index)) {
          throw new IOException("The copy lacks the index " + name + " that its list names");
        }
      }
    }
  }

  private static File beside(File index, String suffix) {
    return new File(index.getParentFile(), index.getName() + suffix);
  }

  static void move(File from, File to) throws IOException {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE);
  }

  private static void remove(File directory) throws IOException {
    if (directory.exists()) {
      DirectoryHelper.removeDirectory(directory);
    }
  }

  private static void removeOrTell(File directory) {
    try {
      remove(directory);
    } catch (IOException | RuntimeException e) {
      LOG.warn("Could not remove the folder {}: remove it by hand", directory.getAbsolutePath(), e);
    }
  }

}
