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
package org.exoplatform.services.jcr.ext.index.persistent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import javax.jcr.Node;
import javax.jcr.NodeIterator;
import javax.jcr.RepositoryException;
import javax.jcr.query.Query;

import org.apache.lucene.index.IndexReader;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.TermDocs;

import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.container.component.RequestLifeCycle;
import org.exoplatform.services.jcr.ext.BaseStandaloneTest;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;
import org.exoplatform.services.jcr.ext.index.persistent.impl.JCRIndexingQueueDAOImpl;
import org.exoplatform.services.jcr.ext.index.persistent.impl.JCRIndexingServiceImpl;
import org.exoplatform.services.jcr.impl.core.NodeImpl;
import org.exoplatform.services.jcr.impl.core.query.SearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.ChangesHolder;
import org.exoplatform.services.jcr.impl.core.query.lucene.FieldNames;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.Util;

/**
 * A queued creation can be applied to an index that already holds the node, for
 * example after the index was copied from another cluster node, or when a batch
 * whose marks were not saved is applied again. The index then still holds one
 * document for each identifier, and none for a node removed since.
 */
public class JCRIndexingServiceReplayedCreationTest extends BaseStandaloneTest {

  private static final String     MARKER    = "replayMarker";

  /** More nodes than the volatile index buffers before it writes them */
  private static final int        PASS_SIZE = 100;

  private JCRIndexingServiceImpl  jcrIndexingService;

  private JCRIndexingQueueDAOImpl indexingQueueDAO;

  private SearchManager           searchManager;

  private SearchIndex             searchIndex;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    indexingQueueDAO = ExoContainerContext.getService(JCRIndexingQueueDAOImpl.class);
    jcrIndexingService = ExoContainerContext.getService(JCRIndexingServiceImpl.class);
    searchManager = (SearchManager) repositoryService.getDefaultRepository()
                                                     .getWorkspaceContainer(WS_NAME)
                                                     .getComponent(SearchManager.class);
    searchIndex = (SearchIndex) searchManager.getHandler();
    RequestLifeCycle.begin(container);
  }

  @Override
  protected void tearDown() throws Exception {
    super.tearDown();
    RequestLifeCycle.end();
  }

  public void testCreationAppliedAgainLeavesOneDocument() throws Exception { // NOSONAR
    Set<String> identifiers = createNodes("creationAppliedAgain", 1);
    List<JCRIndexQueueEntity> creations = findCreations(identifiers);
    // As in a copied index: a persisted index holds the node's document
    flushIndex();
    assertOneDocumentAndOneRowEach(identifiers, "creationAppliedAgain");

    jcrIndexingService.applyIndexChangesOnJCR(creations);
    assertOneDocumentAndOneRowEach(identifiers, "creationAppliedAgain");

    flushIndex();
    jcrIndexingService.applyIndexChangesOnJCR(creations);
    assertOneDocumentAndOneRowEach(identifiers, "creationAppliedAgain");
  }

  public void testPassOfCreationsAppliedAgainLeavesOneDocumentEach() throws Exception { // NOSONAR
    // No flush: past its buffer of pending documents, the volatile index no
    // longer replaces a document that has the same identifier
    Set<String> identifiers = createNodes("passAppliedAgain", PASS_SIZE);

    jcrIndexingService.applyIndexChangesOnJCR(findCreations(identifiers));

    assertOneDocumentAndOneRowEach(identifiers, "passAppliedAgain");
  }

  public void testCreationOfARemovedNodeAppliedAgainLeavesNoDocument() throws Exception { // NOSONAR
    Set<String> identifiers = createNodes("removedSince", 1);
    List<JCRIndexQueueEntity> creations = findCreations(identifiers);
    // The node's document, built while the node exists
    ChangesHolder document = searchManager.getChanges(Collections.emptySet(), identifiers);
    root.getNode("removedSince").remove();
    session.save();
    // As in an index that has not applied the removal: it still holds the node
    searchManager.apply(document);
    flushIndex();
    assertEquals(1, countDocuments(identifiers));

    jcrIndexingService.applyIndexChangesOnJCR(creations);

    assertEquals(0, countDocuments(identifiers));
  }

  /**
   * Creates nodes, which the local index takes at the save, and queues their
   * creations.
   */
  private Set<String> createNodes(String name, int count) throws Exception { // NOSONAR
    Node parent = root.addNode(name);
    Set<String> identifiers = new HashSet<>();
    for (int i = 0; i < count; i++) {
      Node node = parent.addNode("node" + i);
      node.setProperty(MARKER, name);
      identifiers.add(((NodeImpl) node).getInternalIdentifier());
    }
    session.save();
    jcrIndexingService.persistQueueOperations();
    return identifiers;
  }

  private List<JCRIndexQueueEntity> findCreations(Set<String> identifiers) {
    List<JCRIndexQueueEntity> creations = indexingQueueDAO.findAll()
                                                          .stream()
                                                          .filter(operation -> operation.getOperationType()
                                                              == JCRIndexingOperationType.CREATE
                                                              && identifiers.contains(operation.getJcrUUID()))
                                                          .collect(Collectors.toList());
    assertEquals(identifiers.size(), creations.size());
    return creations;
  }

  private void flushIndex() throws IOException {
    searchIndex.getIndexRegister().getDefaultIndex().flush();
  }

  private void assertOneDocumentAndOneRowEach(Set<String> identifiers,
                                              String marker) throws IOException, RepositoryException {
    int documents = countDocuments(identifiers);
    List<String> rows = queryPaths(marker);
    int expected = identifiers.size();
    assertEquals("documents=" + expected + " rows=" + expected + " nodes=" + expected,
                 "documents=" + documents + " rows=" + rows.size() + " nodes=" + new HashSet<>(rows).size());
  }

  private int countDocuments(Set<String> identifiers) throws IOException {
    int count = 0;
    IndexReader reader = searchIndex.getIndexReader();
    try {
      for (String identifier : identifiers) {
        count += countDocuments(reader, identifier);
      }
    } finally {
      Util.closeOrRelease(reader);
    }
    return count;
  }

  private int countDocuments(IndexReader reader, String identifier) throws IOException {
    TermDocs documents = reader.termDocs(new Term(FieldNames.UUID, identifier));
    try {
      int count = 0;
      while (documents.next()) {
        count++;
      }
      return count;
    } finally {
      documents.close();
    }
  }

  private List<String> queryPaths(String marker) throws RepositoryException {
    Query query = workspace.getQueryManager()
                           .createQuery("SELECT * FROM nt:unstructured WHERE " + MARKER + " = '" + marker + "'", Query.SQL);
    List<String> paths = new ArrayList<>();
    for (NodeIterator nodes = query.execute().getNodes(); nodes.hasNext();) {
      paths.add(nodes.nextNode().getPath());
    }
    return paths;
  }

}
