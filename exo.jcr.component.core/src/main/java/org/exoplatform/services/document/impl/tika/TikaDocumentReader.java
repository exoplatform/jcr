/**
 * Copyright (C) 2023 eXo Platform SAS.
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
package org.exoplatform.services.document.impl.tika;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executor;

import org.apache.tika.exception.TikaException;
import org.apache.tika.metadata.DublinCore;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.Office;
import org.apache.tika.metadata.OfficeOpenXMLCore;
import org.apache.tika.metadata.Property;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.ParseContext;
import org.apache.tika.parser.Parser;
import org.apache.tika.parser.ParsingReader;
import org.apache.tika.sax.BodyContentHandler;
import org.apache.xmlbeans.impl.common.SystemCache;
import org.xml.sax.ContentHandler;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import org.exoplatform.commons.utils.QName;
import org.exoplatform.services.document.AdvancedDocumentReader;
import org.exoplatform.services.document.DCMetaData;
import org.exoplatform.services.document.DocumentReadException;
import org.exoplatform.services.document.HandlerNotFoundException;
import org.exoplatform.services.log.ExoLogger;
import org.exoplatform.services.log.Log;

/**
 * Created by The eXo Platform SAS.
 * 
 * <br>Date:
 * @author <a href="karpenko.sergiy@gmail.com">Karpenko Sergiy</a> 
 * @version $Id: TikaDocumentReader.java 111 2008-11-11 11:11:11Z serg $
 */
public class TikaDocumentReader implements AdvancedDocumentReader
{

   private static final Log LOG = ExoLogger.getLogger("exo.core.component.document.TikaDocumentReader");

   private final String mimeType;

   private final Parser parser;
   
   private final Executor executor;

   public TikaDocumentReader(Parser tikaParser, String mimeType, Executor executor) throws HandlerNotFoundException
   {
      this.parser = tikaParser;
      this.mimeType = mimeType;
      this.executor = executor;
   }

   public Reader getContentAsReader(final InputStream is, final String encoding) throws IOException,
      DocumentReadException
   {
      Metadata metadata = new Metadata();
      metadata.set(Metadata.CONTENT_TYPE, mimeType);
      metadata.set(Metadata.CONTENT_ENCODING, encoding);
      ParseContext context = new ParseContext();
      context.set(Parser.class, parser);
      return new ParsingReader(parser, is, metadata, context, executor);
   }

   public Reader getContentAsReader(final InputStream is) throws IOException, DocumentReadException
   {
      Metadata metadata = new Metadata();
      metadata.set(Metadata.CONTENT_TYPE, mimeType);
      ParseContext context = new ParseContext();
      context.set(Parser.class, parser);
      return new ParsingReader(parser, is, metadata, context, executor);

   }

   public String getContentAsText(final InputStream is) throws IOException, DocumentReadException
   {
      if (is.available() == 0)
      {
         return "";
      }
      try
      {
         Metadata metadata = new Metadata();
         metadata.set(Metadata.CONTENT_TYPE, mimeType);

         ContentHandler handler = new BodyContentHandler();
         ParseContext context = new ParseContext();
         context.set(Parser.class, parser);
         // Workaround for XMLBEANS-512 - ensure that when we parse
         //  the file, we start with a fresh XML Parser each time,
         //  and avoid the risk of getting a SaxHandler that's in error
         SystemCache.get().setSaxLoader(null);
         try
         {
            parser.parse(is, handler, metadata, context);
            return handler.toString();
         }
         catch (SAXException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }
         catch (TikaException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }
      }
      finally
      {
         try
         {
            is.close();
         }
         catch (IOException e)
         {
            if (LOG.isTraceEnabled())
            {
               LOG.trace("An exception occurred: " + e.getMessage());
            }
         }
      }
   }

   public String getContentAsText(final InputStream is, final String encoding) throws IOException,
      DocumentReadException
   {
      if (is.available() == 0)
      {
         return "";
      }
      try
      {
         Metadata metadata = new Metadata();
         metadata.set(Metadata.CONTENT_TYPE, mimeType);
         metadata.set(Metadata.CONTENT_ENCODING, encoding);

         ContentHandler handler = new BodyContentHandler();
         ParseContext context = new ParseContext();
         context.set(Parser.class, parser);
         try
         {
            parser.parse(is, handler, metadata, context);
            return handler.toString();
         }
         catch (SAXException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }
         catch (TikaException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }
      }
      finally
      {
         try
         {
            is.close();
         }
         catch (IOException e)
         {
            if (LOG.isTraceEnabled())
            {
               LOG.trace("An exception occurred: " + e.getMessage());
            }
         }
      }
   }

   public String[] getMimeTypes()
   {
      return new String[]{mimeType};
   }

   public Properties getProperties(final InputStream is) throws IOException, DocumentReadException
   {
      if (is.available() == 0)
      {
         return new Properties();
      }
      try
      {
         Metadata metadata = new Metadata();
         metadata.set(Metadata.CONTENT_TYPE, mimeType);

         ContentHandler handler = new DefaultHandler();
         ParseContext context = new ParseContext();
         context.set(Parser.class, parser);
         try
         {
            parser.parse(is, handler, metadata, context);
         }
         catch (SAXException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }
         catch (TikaException e)
         {
            throw new DocumentReadException(e.getMessage(), e);
         }

         // construct Properties set
         Properties props = new Properties();
         convertProperty(metadata, props, DCMetaData.CONTRIBUTOR, new String[]{DublinCore.CONTRIBUTOR.getName(),
             TikaCoreProperties.MODIFIER.getName(), Office.LAST_AUTHOR.getName()});
         convertProperty(metadata, props, DCMetaData.COVERAGE, DublinCore.COVERAGE);
         convertProperty(metadata, props, DCMetaData.CREATOR, new String[]{Office.AUTHOR.getName()});
         if (!props.containsKey(DCMetaData.CREATOR))
         {
            // meta:initial-creator and dc:creator of an OpenDocument file both fill dublin core creator, in the order
            // of meta.xml, and nothing tells them apart: the last one is taken, which is the dc:creator (the last
            // editor) when meta:initial-creator comes first, as writers emit them
            convertLastValue(metadata, props, DCMetaData.CREATOR, DublinCore.CREATOR.getName());
         }
         // different parsers return date in different formats, so keep it as String
         convertProperty(metadata, props, DCMetaData.DATE, new Property[]{DublinCore.DATE,
             TikaCoreProperties.MODIFIED, TikaCoreProperties.CREATED});
         convertProperty(metadata, props, DCMetaData.DESCRIPTION, new String[]{DublinCore.DESCRIPTION.getName(),
             TikaCoreProperties.COMMENTS.getName()});
         convertProperty(metadata, props, DCMetaData.FORMAT, DublinCore.FORMAT);
         convertProperty(metadata, props, DCMetaData.IDENTIFIER, DublinCore.IDENTIFIER);
         convertProperty(metadata, props, DCMetaData.LANGUAGE, DublinCore.LANGUAGE);
         //convertProperty(metadata, props, DCMetaData.?, DublinCore.MODIFIED);
         convertProperty(metadata, props, DCMetaData.PUBLISHER, DublinCore.PUBLISHER);
         convertProperty(metadata, props, DCMetaData.RELATION, DublinCore.RELATION);
         convertProperty(metadata, props, DCMetaData.RESOURCE, DublinCore.SOURCE);
         convertProperty(metadata, props, DCMetaData.RIGHTS, DublinCore.RIGHTS);
         convertSubject(metadata, props);
         convertProperty(metadata, props, DCMetaData.TITLE, DublinCore.TITLE);
         convertProperty(metadata, props, DCMetaData.TYPE, DublinCore.TYPE);

         return props;
      }
      finally
      {
         try
         {
            is.close();
         }
         catch (IOException e)
         {
            if (LOG.isTraceEnabled())
            {
               LOG.trace("An exception occurred: " + e.getMessage());
            }
         }
      }
   }

   /**
    * The subject of a document: its subject property when it has one, else its first dublin core subject which
    * is not one of its keywords (a document's keywords are dublin core subjects too), else its first dublin core
    * subject, else its keywords.
    */
   private void convertSubject(Metadata metadata, Properties props)
   {
      convertProperty(metadata, props, DCMetaData.SUBJECT, new String[]{OfficeOpenXMLCore.SUBJECT.getName()});
      if (props.containsKey(DCMetaData.SUBJECT))
      {
         return;
      }
      List<String> keywords = Arrays.asList(metadata.getValues(Office.KEYWORDS.getName()));
      String[] subjects = metadata.getValues(DublinCore.SUBJECT.getName());
      for (String subject : subjects)
      {
         if (!keywords.contains(subject))
         {
            props.put(DCMetaData.SUBJECT, subject);
            return;
         }
      }
      convertProperty(metadata, props, DCMetaData.SUBJECT,
                      new String[]{DublinCore.SUBJECT.getName(), Office.KEYWORDS.getName()});
   }

   private void convertLastValue(Metadata metadata, Properties props, QName jcrDCProp, String tikaPropertyName)
   {
      String[] values = metadata.getValues(tikaPropertyName);
      if (values.length > 0)
      {
         props.put(jcrDCProp, values[values.length - 1]);
      }
   }

   private void convertProperty(Metadata metadata, Properties props, QName jcrDCProp, Property tikaDCProp)
   {
      String value = (String)metadata.get(tikaDCProp);
      if (value != null)
      {
         props.put(jcrDCProp, value);
      }
   }

   /**
    * Test does Metadata contains property from tikaPropertyNames list. 
    * <p><b>Warning</b> - Order in tikaPropertyNames list is important. 
    * First property from list will be used as a result value.
    * 
    * @param metadata
    * @param props
    * @param jcrDCProp
    * @param tikaPropertyNames
    */
   private void convertProperty(Metadata metadata, Properties props, QName jcrDCProp, String[] tikaPropertyNames)
   {
      for (String propertyName : tikaPropertyNames)
      {
         String value = (String)metadata.get(propertyName);
         if (value != null)
         {
            props.put(jcrDCProp, value);
            return;
         }
      }
   }

   @SuppressWarnings("deprecation")
   private void convertProperty(Metadata metadata, Properties props, QName jcrDCProp, Property[] tikaProperty)
   {
      for (Property property : tikaProperty)
      {
         String value = (String)metadata.get(property);
         if (value != null)
         {
            if (property.equals(DublinCore.DATE) || property.equals(TikaCoreProperties.MODIFIED)
               || property.equals(TikaCoreProperties.CREATED))
            {
               props.put(jcrDCProp, metadata.getDate(property));
               return;
            }
            props.put(jcrDCProp, value);
            return;
         }
      }
   }
}
