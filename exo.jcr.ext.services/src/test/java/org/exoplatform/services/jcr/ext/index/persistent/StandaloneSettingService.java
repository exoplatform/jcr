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

import org.exoplatform.commons.api.persistence.DataInitializer;
import org.exoplatform.commons.event.impl.EventManagerImpl;
import org.exoplatform.container.ExoContainerContext;
import org.exoplatform.settings.jpa.JPASettingServiceImpl;
import org.exoplatform.settings.jpa.SettingContextDAO;
import org.exoplatform.settings.jpa.SettingScopeDAO;
import org.exoplatform.settings.jpa.SettingsDAO;

/**
 * The database's setting service in the standalone test container. Its event
 * manager is no component: as one, it would be a second listener service of
 * the container
 */
public class StandaloneSettingService extends JPASettingServiceImpl {

  public StandaloneSettingService(SettingsDAO settingsDAO,
                                  SettingContextDAO settingContextDAO,
                                  SettingScopeDAO settingScopeDAO,
                                  ExoContainerContext containerContext,
                                  DataInitializer dataInitializer) {
    super(settingsDAO, settingContextDAO, settingScopeDAO, new EventManagerImpl<>(containerContext, null), dataInitializer);
  }

}
