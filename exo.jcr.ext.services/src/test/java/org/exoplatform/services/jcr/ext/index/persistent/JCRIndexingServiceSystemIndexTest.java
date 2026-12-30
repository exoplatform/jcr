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
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import javax.jcr.Node;
import javax.jcr.NodeIterator;
import javax.jcr.RepositoryException;
import javax.jcr.query.Query;
import javax.jcr.version.Version;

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
import org.exoplatform.services.jcr.impl.core.query.SystemSearchManager;
import org.exoplatform.services.jcr.impl.core.query.lucene.ChangesHolder;
import org.exoplatform.services.jcr.impl.core.query.lucene.FieldNames;
import org.exoplatform.services.jcr.impl.core.query.lucene.SearchIndex;
import org.exoplatform.services.jcr.impl.core.query.lucene.Util;

/**
 * A node under /jcr:system is indexed in the system index, which the workspaces
 * share. The server that saves it writes its own system index and queues the
 * operation; the other servers apply the queued operation to theirs. Each test
 * puts the system index back as another server's one, which did not see the
 * save, then applies the queued operations to it.
 */
public class JCRIndexingServiceSystemIndexTest extends BaseStandaloneTest {

  private JCRIndexingServiceImpl  jcrIndexingService;

  private JCRIndexingQueueDAOImpl indexingQueueDAO;

  private SystemSearchManager     systemSearchManager;

  private SearchIndex             systemIndex;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    indexingQueueDAO = ExoContainerContext.getService(JCRIndexingQueueDAOImpl.class);
    jcrIndexingService = ExoContainerContext.getService(JCRIndexingServiceImpl.class);
    systemSearchManager = (SystemSearchManager) repositoryService.getDefaultRepository()
                                                                 .getWorkspaceContainer(WS_NAME)
                                                                 .getComponent(SystemSearchManager.class);
    systemIndex = (SearchIndex) systemSearchManager.getHandler();
    RequestLifeCycle.begin(container);
  }

  @Override
  protected void tearDown() throws Exception {
    super.tearDown();
    RequestLifeCycle.end();
  }

  public void testQueuedCreationOfAVersionedNodeReachesTheSystemIndex() throws Exception { // NOSONAR
    jcrIndexingService.persistQueueOperations();
    long queued = lastQueuedOperation();
    Node node = root.addNode("systemIndexCreation");
    node.addMixin("mix:versionable");
    session.save();
    jcrIndexingService.persistQueueOperations();
    List<JCRIndexQueueEntity> creations = findParentOperations(queued, JCRIndexingOperationType.CREATE);
    Set<String> identifiers = identifiersOf(creations);
    assertTrue(identifiers.contains(identifierOf(node.getVersionHistory())));
    holdNone(identifiers);

    jcrIndexingService.applyIndexChangesOnJCR(creations);
    assertDocuments(1, identifiers);

    // As a batch whose marks were not saved: the same operations once more
    flushSystemIndex();
    jcrIndexingService.applyIndexChangesOnJCR(creations);
    assertDocuments(1, identifiers);
  }

  public void testQueuedChangeOfAVersionedNodeReachesTheSystemIndex() throws Exception { // NOSONAR
    Node node = root.addNode("systemIndexChange");
    node.addMixin("mix:versionable");
    session.save();
    Version version = node.checkin();
    String labels = identifierOf(node.getVersionHistory().getNode("jcr:versionLabels"));
    ChangesHolder before = documentsOf(Set.of(labels));
    jcrIndexingService.persistQueueOperations();
    long queued = lastQueuedOperation();

    node.getVersionHistory().addVersionLabel(version.getName(), "systemIndexLabel", false);
    jcrIndexingService.persistQueueOperations();
    List<JCRIndexQueueEntity> changes = findParentOperations(queued, null);
    assertTrue(identifiersOf(changes).contains(labels));
    holdFormer(before, Set.of(labels));
    String query = "//element(*, nt:versionLabels)[@systemIndexLabel]";
    assertEquals(0, count(query));

    jcrIndexingService.applyIndexChangesOnJCR(changes);
    assertEquals(1, count(query));
    assertDocuments(1, Set.of(labels));
  }

  public void testQueuedRemovalOfAVersionLeavesTheSystemIndex() throws Exception { // NOSONAR
    Node node = root.addNode("systemIndexRemoval");
    node.addMixin("mix:versionable");
    session.save();
    Version first = node.checkin();
    node.checkout();
    node.setProperty("systemIndexProperty", "second");
    session.save();
    node.checkin();
    String versionName = first.getName();
    Set<String> identifiers = Set.of(identifierOf(first), identifierOf(first.getNode("jcr:frozenNode")));
    ChangesHolder before = documentsOf(identifiers);
    jcrIndexingService.persistQueueOperations();
    long queued = lastQueuedOperation();

    node.getVersionHistory().removeVersion(versionName);
    jcrIndexingService.persistQueueOperations();
    // The removals alone: a batch with no creation under /jcr:system
    List<JCRIndexQueueEntity> removals = findParentOperations(queued, JCRIndexingOperationType.DELETE).stream()
                                                                                                     .filter(operation -> identifiers.contains(operation.getJcrUUID()))
                                                                                                     .toList();
    assertEquals(identifiers, identifiersOf(removals));
    holdFormer(before, identifiers);

    jcrIndexingService.applyIndexChangesOnJCR(removals);
    assertDocuments(0, identifiers);

    flushSystemIndex();
    jcrIndexingService.applyIndexChangesOnJCR(removals);
    assertDocuments(0, identifiers);
  }

  public void testQueuedMoveUnderTheSystemNodeReachesTheSystemIndex() throws Exception { // NOSONAR
    Node holder = ((Node) session.getItem("/jcr:system")).addNode("systemIndexMove", "nt:unstructured");
    Node moved = holder.addNode("from").addNode("moved");
    moved.addNode("leaf");
    holder.addNode("to");
    session.save();
    Set<String> identifiers = Set.of(identifierOf(moved));
    ChangesHolder before = documentsOf(identifiers);
    jcrIndexingService.persistQueueOperations();
    long queued = lastQueuedOperation();

    session.move("/jcr:system/systemIndexMove/from/moved", "/jcr:system/systemIndexMove/to/moved");
    session.save();
    jcrIndexingService.persistQueueOperations();
    List<JCRIndexQueueEntity> changes = findParentOperations(queued, null);
    holdFormer(before, identifiers);
    String formerPlace = "/jcr:root/jcr:system/systemIndexMove/from/moved/leaf";
    String newPlace = "/jcr:root/jcr:system/systemIndexMove/to/moved/leaf";
    assertEquals(1, count(formerPlace));
    assertEquals(0, count(newPlace));

    jcrIndexingService.applyIndexChangesOnJCR(changes);
    assertEquals(0, count(formerPlace));
    assertEquals(1, count(newPlace));
    assertDocuments(1, identifiers);
  }

  /** The system index as another server's one: without these documents */
  private void holdNone(Set<String> identifiers) throws Exception { // NOSONAR
    systemSearchManager.apply(systemSearchManager.getChanges(identifiers, Collections.emptySet()));
    flushSystemIndex();
    assertDocuments(0, identifiers);
  }

  /** The system index as another server's one: with these former documents */
  private void holdFormer(ChangesHolder former, Set<String> identifiers) throws Exception { // NOSONAR
    systemSearchManager.apply(systemSearchManager.getChanges(identifiers, Collections.emptySet()));
    systemSearchManager.apply(former);
    flushSystemIndex();
    assertDocuments(1, identifiers);
  }

  /** The documents of these nodes as they are now */
  private ChangesHolder documentsOf(Set<String> identifiers) {
    return systemSearchManager.getChanges(Collections.emptySet(), identifiers);
  }

  private long lastQueuedOperation() {
    return indexingQueueDAO.findAll().stream().mapToLong(JCRIndexQueueEntity::getId).max().orElse(0);
  }

  private List<JCRIndexQueueEntity> findParentOperations(long after, JCRIndexingOperationType type) {
    List<JCRIndexQueueEntity> operations = indexingQueueDAO.findAll()
                                                           .stream()
                                                           .filter(operation -> operation.getId() > after
                                                               && operation.isParentChange()
                                                               && (type == null || operation.getOperationType() == type))
                                                           .toList();
    assertFalse(operations.isEmpty());
    return operations;
  }

  private Set<String> identifiersOf(List<JCRIndexQueueEntity> operations) {
    return operations.stream().map(JCRIndexQueueEntity::getJcrUUID).collect(Collectors.toSet());
  }

  private String identifierOf(Node node) throws RepositoryException {
    return ((NodeImpl) node).getInternalIdentifier();
  }

  private void flushSystemIndex() throws IOException {
    systemIndex.getIndexRegister().getDefaultIndex().flush();
  }

  private void assertDocuments(int expected, Set<String> identifiers) throws IOException {
    IndexReader reader = systemIndex.getIndexReader();
    try {
      for (String identifier : identifiers) {
        assertEquals(identifier, expected, countDocuments(reader, identifier));
      }
    } finally {
      Util.closeOrRelease(reader);
    }
  }

  private int countDocuments(IndexReader reader, String identifier) throws IOException {
    // termDocs(term) of the multi reader answers an identifier with one document
    // at most: seek it instead, to count them all
    TermDocs documents = reader.termDocs();
    try {
      documents.seek(new Term(FieldNames.UUID, identifier));
      int count = 0;
      while (documents.next()) {
        count++;
      }
      return count;
    } finally {
      documents.close();
    }
  }

  private int count(String xpath) throws RepositoryException {
    NodeIterator nodes = workspace.getQueryManager().createQuery(xpath, Query.XPATH).execute().getNodes();
    int count = 0;
    while (nodes.hasNext()) {
      nodes.nextNode();
      count++;
    }
    return count;
  }

}
