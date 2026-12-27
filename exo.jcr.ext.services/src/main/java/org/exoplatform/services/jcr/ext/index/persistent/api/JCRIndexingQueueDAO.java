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
package org.exoplatform.services.jcr.ext.index.persistent.api;

import java.util.Calendar;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.exoplatform.commons.api.persistence.GenericDAO;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexPurgeEntity;
import org.exoplatform.services.jcr.ext.index.persistent.entity.JCRIndexQueueEntity;

public interface JCRIndexingQueueDAO extends GenericDAO<JCRIndexQueueEntity, Long> {

  /**
   * @param offset the number of operations skipped
   * @param limit the maximum number of operations returned
   * @param clusterNodeName a cluster node
   * @param afterId only the operations whose id is greater are read
   * @return the operations the cluster node did not execute, oldest first
   */
  List<JCRIndexQueueEntity> findAllOperationNotExecutedByClusterNode(int offset,
                                                                     int limit,
                                                                     String clusterNodeName,
                                                                     long afterId);

  List<JCRIndexQueueEntity> findAllOperationExecutedByClusterNode(String oldClusterNodeName,
                                                                  String clusterNodeName,
                                                                  long lastExecutedId,
                                                                  int offset,
                                                                  int limit);

  void deleteOperationsByJCRUUID(String removeNodeUUID);

  /**
   * @param clusterNodeName a cluster node
   * @param afterId only the operations whose id is greater are read
   * @return the lowest id, greater than the given one, of the operations the
   *         cluster node did not execute, or null when it executed them all
   */
  Long findLowestOperationIdNotExecutedByClusterNode(String clusterNodeName, long afterId);

  /**
   * @return the greatest id of the queue's operations, or null when the queue
   *         is empty
   */
  Long findGreatestId();

  /**
   * @param before a time
   * @return the greatest id of the operations queued before that time, or null
   *         when there is none
   */
  Long findGreatestIdQueuedBefore(Calendar before);

  /**
   * @param workspace the workspace of the operations
   * @param clusterNodeName the cluster node that executed them
   * @param limit the maximum number of operations returned
   * @return the operations of the workspace that the cluster node executed, in
   *         id order
   */
  List<JCRIndexQueueEntity> findOperationsOfWorkspaceExecutedByClusterNode(String workspace,
                                                                          String clusterNodeName,
                                                                          int limit);

  /**
   * @param workspace the workspace of the operations
   * @param otherClusterNodeName the cluster node that executed them
   * @param clusterNodeName the cluster node that did not execute them
   * @param lastExecutedId the greatest id returned
   * @param queuedBefore the operations queued from that time on are not
   *          returned
   * @param limit the maximum number of operations returned
   * @return the operations of the workspace, up to the id and queued before
   *         the time, that the other cluster node executed and the cluster
   *         node did not, in id order
   */
  List<JCRIndexQueueEntity> findOperationsOfWorkspaceExecutedByAnotherClusterNode(String workspace,
                                                                                 String otherClusterNodeName,
                                                                                 String clusterNodeName,
                                                                                 long lastExecutedId,
                                                                                 Calendar queuedBefore,
                                                                                 int limit);

  /**
   * @param before a time
   * @param afterId only the operations whose id is greater are returned
   * @param upToId the greatest id returned
   * @param limit the maximum number of operations returned
   * @return the operations queued before the time, in id order
   */
  List<JCRIndexQueueEntity> findOperationsQueuedBefore(Calendar before, long afterId, long upToId, int limit);

  /**
   * Removes the operations, in one transaction
   *
   * @param ids the operations' ids
   */
  void deleteOperations(List<Long> ids);

  /**
   * Locks the purge's row until the caller's transaction ends: whoever takes it
   * waits for the one that holds it. It is taken by a purge before it reads the
   * servers, and by a server before it changes what a purge relies on: its own
   * entry, or its marks
   */
  void lockPurge();

  /**
   * @return how far the queue was purged, as the database holds it
   */
  JCRIndexPurgeEntity findPurge();

  /**
   * Moves forward, never back, how far the queue was purged. To be called under
   * {@link #lockPurge()}
   *
   * @param upToId the greatest id about to be removed
   * @param upTo the date of the operation of that id
   */
  void raisePurgedUpTo(long upToId, Calendar upTo);

  /**
   * @return the names of the servers that have a mark on an operation of the
   *         queue
   */
  Set<String> findNodeNames();

  /**
   * @return what the queue knows of each server, by node name
   */
  Map<String, JCRIndexingServer> findServers();

  void saveServer(String nodeName, JCRIndexingServer server);

  void removeServer(String nodeName);

}
