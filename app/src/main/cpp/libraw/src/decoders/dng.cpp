/* -*- C++ -*-
 * Copyright 2019-2025 LibRaw LLC (info@libraw.org)
 *
 LibRaw uses code from dcraw.c -- Dave Coffin's raw photo decoder,
 dcraw.c is copyright 1997-2018 by Dave Coffin, dcoffin a cybercom o net.
 LibRaw do not use RESTRICTED code from dcraw.c

 LibRaw is free software; you can redistribute it and/or modify
 it under the terms of the one of two licenses as you choose:

1. GNU LESSER GENERAL PUBLIC LICENSE version 2.1
   (See file LICENSE.LGPL provided in LibRaw distribution archive for details).

2. COMMON DEVELOPMENT AND DISTRIBUTION LICENSE (CDDL) Version 1.0
   (See file LICENSE.CDDL provided in LibRaw distribution archive for details).

 */

#include "../../internal/dcraw_defs.h"
#ifdef USE_JXL
#include <jxl/decode.h>
#include <vector>
#endif

void LibRaw::vc5_dng_load_raw_placeholder()
{
    // placeholder only, real decoding implemented in GPR SDK
    if(!dng_version)
    	throw LIBRAW_EXCEPTION_IO_EOF; // never reached
    throw LIBRAW_EXCEPTION_UNSUPPORTED_FORMAT;
}
#ifndef USE_JXL
void LibRaw::jxl_dng_load_raw_placeholder()
{
  // placeholder only, real decoding implemented in DNG SDK
  throw LIBRAW_EXCEPTION_UNSUPPORTED_FORMAT;
}
#else
// RawGrade: JPEG XL compressed DNG (DNG 1.7, compression 52546), e.g. Samsung
// "Galaxy RAW". Decodes strips/tiles with libjxl into image[] (legacy 4ch).
void LibRaw::jxl_dng_load_raw_placeholder()
{
  if (!image)
    throw LIBRAW_EXCEPTION_IO_CORRUPT;
  const unsigned nch = colors;
  if (nch < 1 || nch > 4)
    throw LIBRAW_EXCEPTION_UNSUPPORTED_FORMAT;
  const bool tiled = tile_length < INT_MAX && tile_width < INT_MAX && tile_width > 0;
  unsigned tw = tiled ? tile_width : raw_width;
  unsigned th = tiled ? tile_length : raw_height;
  INT64 save = data_offset - 4;
  INT64 fsize = libraw_internal_data.internal_data.input->size();
  std::vector<uint8_t> chunk(1 << 20);
  std::vector<uint16_t> px;
  unsigned trow = 0, tcol = 0;
  JxlDecoder *dec = JxlDecoderCreate(NULL);
  if (!dec)
    throw LIBRAW_EXCEPTION_ALLOC;
  try
  {
    while (trow < raw_height)
    {
      checkCancel();
      INT64 off;
      if (tiled)
      {
        fseek(ifp, save += 4, SEEK_SET);
        off = get4();
      }
      else
        off = data_offset;
      fseek(ifp, off, SEEK_SET);
      JxlDecoderReset(dec);
      if (JxlDecoderSubscribeEvents(dec, JXL_DEC_BASIC_INFO | JXL_DEC_FULL_IMAGE) != JXL_DEC_SUCCESS)
        throw LIBRAW_EXCEPTION_DECODE_RAW;
      JxlDecoderSetKeepOrientation(dec, JXL_TRUE);
      JxlPixelFormat fmt = {nch, JXL_TYPE_UINT16, JXL_NATIVE_ENDIAN, 0};
      JxlBasicInfo bi;
      size_t kept = 0; // bytes of previous chunk not consumed
      bool done = false, eof = false;
      JxlDecoderStatus st = JXL_DEC_NEED_MORE_INPUT;
      while (!done)
      {
        st = JxlDecoderProcessInput(dec);
        switch (st)
        {
        case JXL_DEC_NEED_MORE_INPUT:
        {
          if (eof)
            throw LIBRAW_EXCEPTION_IO_EOF;
          size_t remaining = JxlDecoderReleaseInput(dec);
          if (remaining)
            memmove(chunk.data(), chunk.data() + kept - remaining, remaining);
          if (remaining == chunk.size())
            chunk.resize(chunk.size() * 2);
          size_t want = chunk.size() - remaining;
          INT64 pos = ftell(ifp);
          if (pos + INT64(want) > fsize)
            want = size_t(MAX(INT64(0), fsize - pos));
          size_t got = want ? fread(chunk.data() + remaining, 1, want, ifp) : 0;
          if (!got)
            eof = true;
          kept = remaining + got;
          JxlDecoderSetInput(dec, chunk.data(), kept);
          if (eof)
            JxlDecoderCloseInput(dec);
          break;
        }
        case JXL_DEC_BASIC_INFO:
          if (JxlDecoderGetBasicInfo(dec, &bi) != JXL_DEC_SUCCESS)
            throw LIBRAW_EXCEPTION_DECODE_RAW;
          if (bi.xsize < 1 || bi.ysize < 1 || bi.xsize > 65535 || bi.ysize > 65535)
            throw LIBRAW_EXCEPTION_IO_CORRUPT;
          tw = bi.xsize;
          th = bi.ysize;
          break;
        case JXL_DEC_NEED_IMAGE_OUT_BUFFER:
        {
          size_t need = 0;
          if (JxlDecoderImageOutBufferSize(dec, &fmt, &need) != JXL_DEC_SUCCESS)
            throw LIBRAW_EXCEPTION_DECODE_RAW;
          px.resize(need / 2 + 1);
          if (JxlDecoderSetImageOutBuffer(dec, &fmt, px.data(), need) != JXL_DEC_SUCCESS)
            throw LIBRAW_EXCEPTION_DECODE_RAW;
          break;
        }
        case JXL_DEC_FULL_IMAGE:
          done = true;
          break;
        case JXL_DEC_SUCCESS:
          done = true;
          break;
        default:
          throw LIBRAW_EXCEPTION_DECODE_RAW;
        }
      }
      // libjxl scales integer output to the full 16-bit range; undo that for
      // codestreams with fewer bits so values match WhiteLevel.
      unsigned bits = bi.bits_per_sample ? bi.bits_per_sample : 16;
      double sc = bits < 16 ? double((1u << bits) - 1) / 65535.0 : 1.0;
      for (unsigned r = 0; r < th && trow + r < height; r++)
      {
        const uint16_t *src = px.data() + size_t(r) * tw * nch;
        ushort(*dst)[4] = image + size_t(trow + r) * width + tcol;
        for (unsigned c0 = 0; c0 < tw && tcol + c0 < width; c0++)
          for (unsigned c = 0; c < nch; c++)
          {
            uint16_t v = src[c0 * nch + c];
            dst[c0][c] = bits < 16 ? ushort(v * sc + 0.5) : v;
          }
      }
      if (!tiled)
        break;
      if ((tcol += tile_width) >= raw_width)
        trow += tile_length + (tcol = 0);
    }
  }
  catch (...)
  {
    JxlDecoderDestroy(dec);
    throw;
  }
  JxlDecoderDestroy(dec);
}
#endif

void LibRaw::adobe_copy_pixel(unsigned row, unsigned col, ushort **rp)
{
  int c;

  if (tiff_samples == 2 && shot_select)
    (*rp)++;
  if (raw_image)
  {
    if (row < raw_height && col < raw_width)
      RAW(row, col) = curve[**rp];
    *rp += tiff_samples;
  }
  else
  {
    if (row < raw_height && col < raw_width)
      FORC(int(tiff_samples))
    image[row * raw_width + col][c] = curve[(*rp)[c]];
    *rp += tiff_samples;
  }
  if (tiff_samples == 2 && shot_select)
    (*rp)--;
}
void LibRaw::lossless_dng_load_raw()
{
  unsigned trow = 0, tcol = 0, jwide, jrow, jcol, row, col, i, j;
  INT64 save;
  struct jhead jh;
  ushort *rp;

  int ss = shot_select;
  shot_select = libraw_internal_data.unpacker_data.dng_frames[LIM(ss,0,(LIBRAW_IFD_MAXCOUNT*2-1))] & 0xff;

  while (trow < raw_height)
  {
    checkCancel();
    save = ftell(ifp);
    if (tile_length < INT_MAX)
      fseek(ifp, get4(), SEEK_SET);
    if (!ljpeg_start(&jh, 0))
      break;
    jwide = jh.wide;
    if (filters || colors == 1)
      jwide *= jh.clrs;

    if(filters && (tiff_samples == 2)) // Fuji Super CCD
        jwide /= 2;
    try
    {
      switch (jh.algo)
      {
      case 0xc1:
		if (tiff_samples > 1)
			throw LIBRAW_EXCEPTION_IO_CORRUPT;
        jh.vpred[0] = 16384;
        getbits(-1);
        for (jrow = 0; jrow + 7 < (unsigned)jh.high; jrow += 8)
        {
          checkCancel();
          for (jcol = 0; jcol + 7 < (unsigned)jh.wide; jcol += 8)
          {
            ljpeg_idct(&jh);
            rp = jh.idct;
            row = trow + jcol / tile_width + jrow * 2;
            col = tcol + jcol % tile_width;
            for (i = 0; i < 16; i += 2)
              for (j = 0; j < 8; j++)
                adobe_copy_pixel(row + i, col + j, &rp);
          }
        }
        break;
      case 0xc3:
        for (row = col = jrow = 0; jrow < (unsigned)jh.high; jrow++)
        {
          checkCancel();
          rp = ljpeg_row(jrow, &jh);
          if (tiff_samples == 1 && jh.clrs > 1 && jh.clrs * jwide == raw_width)
            for (jcol = 0; jcol < jwide * jh.clrs; jcol++)
            {
              adobe_copy_pixel(trow + row, tcol + col, &rp);
              if (++col >= tile_width || col >= raw_width)
                row += 1 + (col = 0);
            }
          else
            for (jcol = 0; jcol < jwide; jcol++)
            {
              adobe_copy_pixel(trow + row, tcol + col, &rp);
              if (++col >= tile_width || col >= raw_width)
                row += 1 + (col = 0);
            }
        }
      }
    }
    catch (...)
    {
      ljpeg_end(&jh);
      shot_select = ss;
      throw;
    }
    fseek(ifp, save + 4, SEEK_SET);
    if ((tcol += tile_width) >= raw_width)
      trow += tile_length + (tcol = 0);
    ljpeg_end(&jh);
  }
  shot_select = ss;
}

void LibRaw::packed_dng_load_raw()
{
  ushort *pixel, *rp;
  unsigned row, col;

  if (tile_length < INT_MAX)
  {
      packed_tiled_dng_load_raw();
      return;
  }

  int ss = shot_select;
  shot_select = libraw_internal_data.unpacker_data.dng_frames[LIM(ss,0,(LIBRAW_IFD_MAXCOUNT*2-1))] & 0xff;

  pixel = (ushort *)calloc(raw_width, tiff_samples * sizeof *pixel);
  try
  {
    for (row = 0; row < raw_height; row++)
    {
      checkCancel();
      if (tiff_bps == 16)
        read_shorts(pixel, raw_width * tiff_samples);
      else
      {
        getbits(-1);
        for (col = 0; col < raw_width * tiff_samples; col++)
          pixel[col] = getbits(tiff_bps);
      }
      for (rp = pixel, col = 0; col < raw_width; col++)
        adobe_copy_pixel(row, col, &rp);
    }
  }
  catch (...)
  {
    free(pixel);
    shot_select = ss;
    throw;
  }
  free(pixel);
  shot_select = ss;
}
#ifdef NO_JPEG
void LibRaw::lossy_dng_load_raw() {}
#else

static void jpegErrorExit_d(j_common_ptr /*cinfo*/)
{
  throw LIBRAW_EXCEPTION_DECODE_JPEG;
}

void LibRaw::lossy_dng_load_raw()
{
  if (!image)
    throw LIBRAW_EXCEPTION_IO_CORRUPT;
  struct jpeg_decompress_struct cinfo;

  unsigned sorder = order, ntags, opcode, deg, i, j, c;
  unsigned trow = 0, tcol = 0, row, col;
  INT64 save = data_offset - 4;
  ushort cur[4][256];
  double coeff[9], tot;

  // Initialize the whole curve table with the default gamma curve first:
  // an OpcodeList2 tag (meta_offset) carrying zero opcodes, or none of type
  // PolynomialMap(8), must not leave cur[][] uninitialized.
  gamma_curve(1 / 2.4, 12.92, 1, 255);
  FORC4 memcpy(cur[c], curve, sizeof cur[0]);

  if (meta_offset)
  {
    fseek(ifp, meta_offset, SEEK_SET);
    order = 0x4d4d;
    ntags = get4();
    while (ntags--)
    {
      opcode = get4();
      get4();
      get4();
      if (opcode != 8)
      {
        fseek(ifp, get4(), SEEK_CUR);
        continue;
      }
      fseek(ifp, 20, SEEK_CUR);
      if ((c = get4()) > 3)
        break;
      fseek(ifp, 12, SEEK_CUR);
      if ((deg = get4()) > 8)
        break;
      for (i = 0; i <= deg && i < 9; i++)
        coeff[i] = getreal(LIBRAW_EXIFTAG_TYPE_DOUBLE);
      for (i = 0; i < 256; i++)
      {
        for (tot = j = 0; j <= deg; j++)
          tot += coeff[j] * pow(i / 255.0, (int)j);
        cur[c][i] = (ushort)(tot * 0xffff);
      }
    }
    order = sorder;
  }

  struct jpeg_error_mgr pub;
  cinfo.err = jpeg_std_error(&pub);
  pub.error_exit = jpegErrorExit_d;

  std::vector<JSAMPLE> buf;

  jpeg_create_decompress(&cinfo);

  while (trow < raw_height)
  {
    fseek(ifp, save += 4, SEEK_SET);
    if (tile_length < INT_MAX)
      fseek(ifp, get4(), SEEK_SET);
    if (libraw_internal_data.internal_data.input->jpeg_src(&cinfo) == -1)
    {
      jpeg_destroy_decompress(&cinfo);
      throw LIBRAW_EXCEPTION_DECODE_JPEG;
    }
    jpeg_read_header(&cinfo, TRUE);
    jpeg_start_decompress(&cinfo);
	if (cinfo.output_components != colors)
		throw LIBRAW_EXCEPTION_DECODE_JPEG;

	if (buf.size() < cinfo.output_width * cinfo.output_components)
		buf = std::vector<JSAMPLE>(cinfo.output_width * cinfo.output_components,0);

    try
    {
      JSAMPLE *buffer_array[1];
      buffer_array[0] = buf.data();
      while (cinfo.output_scanline < cinfo.output_height &&
             (row = trow + cinfo.output_scanline) < height)
      {
        checkCancel();
        jpeg_read_scanlines(&cinfo, buffer_array, 1);
        for (col = 0; col < cinfo.output_width && tcol + col < width; col++)
        {
          FORC(colors) image[row * width + tcol + col][c] = cur[c][buf[col*colors+c]];
        }
      }
    }
    catch (...)
    {
      jpeg_destroy_decompress(&cinfo);
      throw;
    }
    jpeg_abort_decompress(&cinfo);
    if ((tcol += tile_width) >= raw_width)
      trow += tile_length + (tcol = 0);
  }
  jpeg_destroy_decompress(&cinfo);
  maximum = 0xffff;
}
#endif
