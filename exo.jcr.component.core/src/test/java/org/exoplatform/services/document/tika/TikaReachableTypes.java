/**
 * Copyright (C) 2026 eXo Platform SAS.
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Affero General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, see<http://www.gnu.org/licenses/>.
*/
package org.exoplatform.services.document.tika;

import java.io.InputStream;

/**
 * The content types that only Tika serves: a reader registered in
 * configuration.xml wins over the parsers of tika-config.xml, so HTML,
 * PDF, plain text, XML, the Word, Excel and PowerPoint formats and the main
 * OpenDocument formats never reach Tika.
 */
public enum TikaReachableTypes {

   SVG("image/svg+xml", "tika-types/sample.svg"),
   VISIO("application/vnd.visio", "tika-types/sample.vsd"),
   XLSB("application/vnd.ms-excel.sheet.binary.macroenabled.12", "tika-types/sample.xlsb"),
   MSOFFICE("application/x-tika-msoffice", "tika-types/sample-msoffice.xls"),
   XLTX("application/vnd.openxmlformats-officedocument.spreadsheetml.template", "tika-types/sample.xltx"),
   XLSM("application/vnd.ms-excel.sheet.macroenabled.12", "tika-types/sample.xlsm"),
   POTX("application/vnd.openxmlformats-officedocument.presentationml.template", "tika-types/sample.potx"),
   OTT("application/vnd.oasis.opendocument.text-template", "tika-types/sample.ott"),
   OTS("application/vnd.oasis.opendocument.spreadsheet-template", "tika-types/sample.ots"),
   PNG("image/png", "tika-types/sample.png"),
   JPEG("image/jpeg", "tika-types/sample.jpg"),
   GIF("image/gif", "tika-types/sample.gif"),
   BMP("image/bmp", "tika-types/sample.bmp"),
   TIFF("image/tiff", "tika-types/sample.tiff"),
   JAVA_CLASS("application/x-tika-java-class", "tika-types/sample-class.bin"),
   MP3("audio/mpeg", "tika-types/sample.mp3"),
   MIDI("audio/midi", "tika-types/sample.mid"),
   WAV("audio/x-wav", "tika-types/sample.wav"),
   AU("audio/basic", "tika-types/sample.au"),
   AIFF("audio/x-aiff", "tika-types/sample.aiff"),
   RTF("application/rtf", "tika-types/sample.rtf"),
   TEXT_RTF("text/rtf", "tika-types/sample.rtf"),
   CSV("text/csv", "tika-types/sample.csv"),
   TSV("text/tab-separated-values", "tika-types/sample.tsv");

   private final String mimeType;

   private final String resource;

   TikaReachableTypes(String mimeType, String resource) {
      this.mimeType = mimeType;
      this.resource = resource;
   }

   public String getMimeType() {
      return mimeType;
   }

   public InputStream openStream() {
      InputStream is = TikaReachableTypes.class.getClassLoader().getResourceAsStream(resource);
      if (is == null) {
         throw new IllegalStateException("Fixture not found: " + resource);
      }
      return is;
   }

}
