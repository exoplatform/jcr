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
import java.util.List;

import org.exoplatform.commons.api.persistence.ExoTransactional;
import org.exoplatform.commons.persistence.impl.GenericDAOJPAImpl;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingQueueDAO;
import org.exoplatform.services.jcr.ext.index.persistent.api.JCRIndexingService;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;

public class JCRIndexingQueueDAOImpl extends GenericDAOJPAImpl<JCRIndexQueueEntity, Long> implements JCRIndexingQueueDAO {

  private static final String CLUSTER_NODE_NAME = "clusterNodeName";

  private static final String AFTER_ID          = "afterId";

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
                             .setParameter("workspace", workspaceOf(workspace))
                             .setParameter("parentChange", isSystemIndex(workspace))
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
                             .setParameter("workspace", workspaceOf(workspace))
                             .setParameter("parentChange", isSystemIndex(workspace))
                             .setParameter("lastExecutedId", lastExecutedId)
                             .setParameter("otherClusterNodeName", otherClusterNodeName)
                             .setParameter("queuedBefore", queuedBefore)
                             .setParameter(CLUSTER_NODE_NAME, clusterNodeName)
                             .setMaxResults(limit)
                             .getResultList();
  }

  @Override
  @ExoTransactional
  public void deleteOperationsByJCRUUID(String removeNodeUUID) {
    getEntityManager().createNamedQuery("JCRIndexingQueue.deleteOperationsByJCRUUID")
                      .setParameter("jcrUUID", removeNodeUUID)
                      .executeUpdate();
  }

  // A system index is named after the system workspace, which queues its changes
  private static String workspaceOf(String index) {
    return isSystemIndex(index) ? index.substring(0, index.length() - JCRIndexingService.SYSTEM_INDEX_SUFFIX.length()) : index;
  }

  private static boolean isSystemIndex(String index) {
    return index.endsWith(JCRIndexingService.SYSTEM_INDEX_SUFFIX);
  }
}
