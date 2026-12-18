// A Hald CLUT is a table, not a photograph. Read the stored samples in scanline
// order, without ICC conversion, resizing, premultiplication or EXIF rotation.
#pragma once
#include "lut_stock.hpp"
#include <zlib.h>

namespace spk::lut {
inline bool is_png(const std::string& bytes) {
    return bytes.size() >= 8 && std::memcmp(bytes.data(), "\x89PNG\r\n\x1a\n", 8) == 0;
}

// Non-interlaced true-colour PNGs only. Check geometry and CRCs before inflating
// into a fixed buffer (level 8: 512 rows of at most 4097 bytes).
inline bool parse_hald(const std::string& bytes, Cube& cube, std::string& error) {
    error = "invalid Hald PNG";
    if (!is_png(bytes)) return false;
    using Byte = unsigned char;
    auto be = [](const Byte* p) {
        return (uint32_t)p[0]<<24 | (uint32_t)p[1]<<16 | (uint32_t)p[2]<<8 | p[3];
    };
    const auto* raw = (const Byte*)bytes.data();
    int side=0, depth=0, channels=0, level=0;
    std::vector<Byte> data;
    bool complete = false;
    for (size_t pos=8; bytes.size()-pos >= 12;) {
        const size_t n = be(raw+pos);
        if (n > bytes.size()-pos-12) return false;
        const Byte *tag = raw+pos+4, *p = tag+4;
        if (crc32(0,tag,(uInt)n+4) != be(p+n)) return false;
        auto is = [&](const char* s) { return std::memcmp(tag,s,4) == 0; };
        if (pos==8) {
            if (!is("IHDR") || n!=13 || be(p)!=be(p+4)) return false;
            for (int i=2;i<=8;++i) if (be(p)==(unsigned)(i*i*i)) level=i;
            if (!level || (p[8]!=8 && p[8]!=16) || (p[9]!=2 && p[9]!=6) || p[10] || p[11] || p[12]) return false;
            side = level*level*level;
            depth = p[8]/8;
            channels = p[9]==6 ? 4 : 3;
        } else if (is("IDAT")) data.insert(data.end(),p,p+n);
        else if (is("IEND")) { complete = n==0 && pos+12==bytes.size(); break; }
        else if (is("tRNS") || is("acTL") || (!(tag[0]&32) && !is("PLTE"))) return false;
        pos += n+12;
    }
    if (!complete || data.empty()) return false;
    const int step = depth*channels, stride = 1+step*side;
    uLongf len = stride*side;
    std::vector<Byte> scan(len);
    if (uncompress(scan.data(),&len,data.data(),(uLong)data.size()) != Z_OK || len!=scan.size()) return false;
    cube = Cube();
    cube.hald_level = level;
    const int grid = cube.size = level*level;
    cube.rgb.resize(3*side*side);
    for (int y=0;y<side;++y) {
        Byte* row = scan.data()+y*stride+1;
        const int filter = row[-1];
        if (filter>4) return false;
        for (int x=0;x<stride-1;++x) {
            const int a = x>=step ? row[x-step] : 0, b = y ? row[x-stride] : 0;
            const int c = y && x>=step ? row[x-stride-step] : 0;
            int delta = 0;
            if (filter==1) delta=a;
            if (filter==2) delta=b;
            if (filter==3) delta=(a+b)/2;
            if (filter==4) {
                const int pa=std::abs(b-c), pb=std::abs(a-c), pc=std::abs(a+b-2*c);
                delta = (pa<=pb && pa<=pc) ? a : (pb<=pc ? b : c);
            }
            row[x] = (Byte)(row[x]+delta);
        }
        for (int x=0;x<side;++x) {
            const int i=y*side+x, index=(i%grid*grid+i/grid%grid)*grid+i/(grid*grid);
            const auto* p = row+x*step;
            for (int c=0;c<channels;++c, p+=depth) {
                const int v = depth==1 ? 257*p[0] : 256*p[0]+p[1];
                if (c<3) cube.rgb[3*index+c] = v/65535.f;
                else if (v!=65535) return false;
            }
        }
    }
    error.clear();
    return true;
}
} // namespace spk::lut
