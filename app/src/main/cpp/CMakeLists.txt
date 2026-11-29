cmake_minimum_required(VERSION 3.22.1)
project(rawgrade CXX)

set(LIBRAW_SRC
    libraw/src/libraw_datastream.cpp
    libraw/src/libraw_c_api.cpp
    libraw/src/tables/cameralist.cpp
    libraw/src/decoders/fuji_compressed.cpp
    libraw/src/decoders/crx.cpp
    libraw/src/decoders/pana8.cpp
    libraw/src/decoders/fp_dng.cpp
    libraw/src/decoders/decoders_libraw.cpp
    libraw/src/decoders/olympus14.cpp
    libraw/src/decoders/sonycc.cpp
    libraw/src/decompressors/losslessjpeg.cpp
    libraw/src/decoders/unpack.cpp
    libraw/src/decoders/unpack_thumb.cpp
    libraw/src/integration/rawspeed_glue.cpp
    libraw/src/integration/dngsdk_glue.cpp
    libraw/src/tables/colorconst.cpp
    libraw/src/utils/utils_libraw.cpp
    libraw/src/utils/init_close_utils.cpp
    libraw/src/utils/decoder_info.cpp
    libraw/src/utils/open.cpp
    libraw/src/utils/phaseone_processing.cpp
    libraw/src/utils/thumb_utils.cpp
    libraw/src/write/tiff_writer.cpp
    libraw/src/preprocessing/subtract_black.cpp
    libraw/src/postprocessing/postprocessing_utils.cpp
    libraw/src/postprocessing/dcraw_process.cpp
    libraw/src/preprocessing/raw2image.cpp
    libraw/src/postprocessing/mem_image.cpp
    libraw/src/x3f/x3f_utils_patched.cpp
    libraw/src/x3f/x3f_parse_process.cpp
    libraw/src/utils/read_utils.cpp
    libraw/src/utils/curves.cpp
    libraw/src/utils/utils_dcraw.cpp
    libraw/src/tables/colordata.cpp
    libraw/src/decoders/canon_600.cpp
    libraw/src/decoders/decoders_dcraw.cpp
    libraw/src/decoders/decoders_libraw_dcrdefs.cpp
    libraw/src/decoders/generic.cpp
    libraw/src/decoders/kodak_decoders.cpp
    libraw/src/decoders/dng.cpp
    libraw/src/decoders/smal.cpp
    libraw/src/decoders/load_mfbacks.cpp
    libraw/src/metadata/sony.cpp
    libraw/src/metadata/nikon.cpp
    libraw/src/metadata/samsung.cpp
    libraw/src/metadata/cr3_parser.cpp
    libraw/src/metadata/canon.cpp
    libraw/src/metadata/epson.cpp
    libraw/src/metadata/olympus.cpp
    libraw/src/metadata/leica.cpp
    libraw/src/metadata/fuji.cpp
    libraw/src/metadata/adobepano.cpp
    libraw/src/metadata/pentax.cpp
    libraw/src/metadata/p1.cpp
    libraw/src/metadata/makernotes.cpp
    libraw/src/metadata/exif_gps.cpp
    libraw/src/metadata/kodak.cpp
    libraw/src/metadata/tiff.cpp
    libraw/src/metadata/ciff.cpp
    libraw/src/metadata/mediumformat.cpp
    libraw/src/metadata/minolta.cpp
    libraw/src/metadata/identify_tools.cpp
    libraw/src/metadata/hasselblad_model.cpp
    libraw/src/metadata/normalize_model.cpp
    libraw/src/metadata/identify.cpp
    libraw/src/metadata/misc_parsers.cpp
    libraw/src/tables/wblists.cpp
    libraw/src/postprocessing/postprocessing_aux.cpp
    libraw/src/postprocessing/postprocessing_utils_dcrdefs.cpp
    libraw/src/postprocessing/aspect_ratio.cpp
    libraw/src/demosaic/misc_demosaic.cpp
    libraw/src/demosaic/xtrans_demosaic.cpp
    libraw/src/demosaic/ahd_demosaic.cpp
    libraw/src/demosaic/dht_demosaic.cpp
    libraw/src/demosaic/aahd_demosaic.cpp
    libraw/src/demosaic/dcb_demosaic.cpp
    libraw/src/write/file_write.cpp
    libraw/src/preprocessing/ext_preprocess.cpp
    libraw/src/write/apply_profile.cpp
)

add_library(raw_r STATIC ${LIBRAW_SRC})
target_include_directories(raw_r PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/libraw)
target_compile_definitions(raw_r PUBLIC LIBRAW_NOTHREADS USE_ZLIB USE_JXL JXL_STATIC_DEFINE)

# libjxl (decoder for JPEG XL DNGs, DNG 1.7) prebuilt by third_party/build_jxl.sh
set(JXL_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/jxl-out/${ANDROID_ABI})
target_include_directories(raw_r PUBLIC ${JXL_DIR}/include)
target_link_libraries(raw_r PUBLIC
    ${JXL_DIR}/lib/libjxl.a ${JXL_DIR}/lib/libjxl_cms.a ${JXL_DIR}/lib/libhwy.a
    ${JXL_DIR}/lib/libbrotlidec.a ${JXL_DIR}/lib/libbrotlicommon.a)
target_compile_options(raw_r PRIVATE -O3 -w -fno-strict-aliasing)

add_library(rawgrade SHARED bridge.cpp decode.cpp grade.cpp)
target_compile_options(rawgrade PRIVATE -O3 -ffast-math)
target_link_libraries(rawgrade raw_r z jnigraphics log)
target_link_options(rawgrade PRIVATE "-Wl,-z,max-page-size=16384")
