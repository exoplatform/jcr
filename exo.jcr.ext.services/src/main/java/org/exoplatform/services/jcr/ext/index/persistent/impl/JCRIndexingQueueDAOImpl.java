/* 
* Copyright (C) 2003-2020 eXo Platform SAS.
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

import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.exoplatform.commons.api.persistence.ExoTransactional;
import org.exoplatform.commons.api.settings.SettingService;
import org.exoplatform.commons.api.settings.SettingValue;
import org.exoplatform.commons.api.settings.data.Context;
import org.exoplatform.commons.api.settings.data.Scope;
import org.exoplatform.commons.persistence.impl.GenericDAOJPAImpl;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingQueueDAO;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingServer;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexPurgeEntity;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;

/**
 * Its transactional methods keep {@code @ExoTransactional}, deprecated for new
 * code: {@code @ContainerTransactional(atomic = true)} rolls back what a method
 * wrote before it threw, where this one commits it, and opens a request lifecycle
 * around the call
 */
public class JCRIndexingQueueDAOImpl extends GenericDAOJPAImpl<JCRIndexQueueEntity, Long> implements JCRIndexingQueueDAO {

  private static final String CLUSTER_NODE_NAME = "clusterNodeName";

  private static final String AFTER_ID          = "afterId";

  private static final Scope  SERVERS_SCOPE     = Scope.APPLICATION.id("jcr-indexing-queue");

  private final SettingService settingService;

  public JCRIndexingQueueDAOImpl(SettingService settingService) {
    this.settingService = settingService;
  }

  @Override
  @ExoTransactional
  public List<JCRIndexQueueEntity> findAllOperationNotExecutedByClusterNode(int offset,
                                                                            int limit,
                                                                            String clusterNodeName,
                                                                            long afterId) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findAllOperationNotExecutedByClusterNode",
                                               JCRIndexQueueEntity.class)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setParameter(AFTER_ID, afterId)
                             .setFirstResult(offset)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  public List<JCRIndexQueueEntity> findAllOperationExecutedByClusterNode(String oldClusterNodeName,
                                                                         String clusterNodeName,
                                                                         long lastExecutedId,
                                                                         int offset,
                                                                         int limit) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findAllOperationNotExecutedByClusterNodePreceedingAnID",
                                               JCRIndexQueueEntity.class)
                             .setParameter("lastExecutedId", lastExecutedId)
                             .setParameter("oldClusterNodeName", oldClusterNodeName)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setFirstResult(offset)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  public List<JCRIndexQueueEntity> findOperationsOfWorkspaceExecutedByClusterNode(String workspace,
                                                                                 String clusterNodeName,
                                                                                 int limit) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findOperationsOfWorkspaceExecutedByClusterNode",
                                               JCRIndexQueueEntity.class)
                             .setParameter("workspace", workspace)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  @ExoTransactional
  public Long findLowestOperationIdNotExecutedByClusterNode(String clusterNodeName, long afterId) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findLowestOperationIdNotExecutedByClusterNode", Long.class)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setParameter(AFTER_ID, afterId)
                             .getSingleResult();
  }

  @Override
  @ExoTransactional
  public Long findGreatestId() {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findGreatestId", Long.class).getSingleResult();
  }

  @Override
  @ExoTransactional
  public Long findGreatestIdQueuedBefore(Calendar before) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findGreatestIdQueuedBefore", Long.class)
                             .setParameter("before", before)
                             .setMaxResults(1)
                             .getResultStream()
                             .findFirst()
                             .orElse(null);
  }

  @Override
  public List<JCRIndexQueueEntity> findOperationsOfWorkspaceExecutedByAnotherClusterNode(String workspace,
                                                                                        String otherClusterNodeName,
                                                                                        String clusterNodeName,
                                                                                        long lastExecutedId,
                                                                                        Calendar queuedBefore,
                                                                                        int limit) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findOperationsOfWorkspaceExecutedByAnotherClusterNodeUpToAnID",
                                               JCRIndexQueueEntity.class)
                             .setParameter("workspace", workspace)
                             .setParameter("lastExecutedId", lastExecutedId)
                             .setParameter("otherClusterNodeName", otherClusterNodeName)
                             .setParameter("queuedBefore", queuedBefore)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  @ExoTransactional
  public List<JCRIndexQueueEntity> findOperationsQueuedBefore(Calendar before, long afterId, long upToId, int limit) {
    return getEntityManager().createNamedQuery("JCRIndexingQueue.findOperationsQueuedBefore", JCRIndexQueueEntity.class)
                             .setParameter("before", before)
                             .setParameter(AFTER_ID, afterId)
                             .setParameter("upToId", upToId)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  @ExoTransactional
  public void deleteOperations(List<Long> ids) {
    getEntityManager().createNamedQuery("JCRIndexingQueue.deleteOperationsByIds")
                      .setParameter("ids", ids)
                      .executeUpdate();
  }

  @Override
  @ExoTransactional
  public void lockPurge() {
    int locked = getEntityManager().createNamedQuery("JCRIndexingPurge.lock")
                                   .setParameter("id", JCRIndexPurgeEntity.ROW_ID)
                                   .executeUpdate();
    if (locked == 0) {
      getEntityManager().persist(new JCRIndexPurgeEntity());
      getEntityManager().flush();
    }
  }

  @Override
  @ExoTransactional
  public JCRIndexPurgeEntity findPurge() {
    JCRIndexPurgeEntity purge = getEntityManager().find(JCRIndexPurgeEntity.class, JCRIndexPurgeEntity.ROW_ID);
    if (purge == null) {
      return new JCRIndexPurgeEntity();
    }
    getEntityManager().refresh(purge);
    return purge;
  }

  @Override
  @ExoTransactional
  public void raisePurgedUpTo(long upToId, Calendar upTo) {
    JCRIndexPurgeEntity purge = findPurge();
    if (purge.getPurgedUpToId() < upToId) {
      purge.setPurgedUpToId(upToId);
      purge.setPurgedUpTo(upTo);
    }
  }

  @Override
  @ExoTransactional
  public Set<String> findNodeNames() {
    return new HashSet<>(getEntityManager().createNamedQuery("JCRIndexingQueue.findNodeNames", String.class).getResultList());
  }

  @Override
  @ExoTransactional
  public Map<String, JCRIndexingServer> findServers() {
    return settingService.getSettingsByContextAndScope(Context.GLOBAL.getName(),
                                                       Context.GLOBAL.getId(),
                                                       SERVERS_SCOPE.getName(),
                                                       SERVERS_SCOPE.getId())
                         .entrySet()
                         .stream()
                         .collect(Collectors.toMap(Map.Entry::getKey,
                                                   entry -> JCRIndexingServer.of(String.valueOf(entry.getValue().getValue()))));
  }

  @Override
  @ExoTransactional
  public void saveServer(String nodeName, JCRIndexingServer server) {
    settingService.set(Context.GLOBAL, SERVERS_SCOPE, nodeName, SettingValue.create(server.toValue()));
  }

  @Override
  @ExoTransactional
  public void removeServer(String nodeName) {
    settingService.remove(Context.GLOBAL, SERVERS_SCOPE, nodeName);
  }

  @Override
  @ExoTransactional
  public void deleteOperationsByJCRUUID(String removeNodeUUID) {
    getEntityManager().createNamedQuery("JCRIndexingQueue.deleteOperationsByJCRUUID")
                      .setParameter("jcrUUID", removeNodeUUID)
                      .executeUpdate();
  }

}
