#pragma once
#include <stdint.h>
#include <string.h>

// Two ESP32s, little endian. A polls, B answers. Retries repeat the same bytes.
// The radio CRC protects a packet. Only the phones terminate TLS.
struct __attribute__((packed)) Packet {
  uint32_t src, dst;
  uint16_t seq, next;
  uint8_t size, bytes[19];
};
static_assert(sizeof(Packet)==32,"RF24 payload");
struct Link {
  Packet out{};
  bool paired=false;
  void reset(uint32_t nonce) {out=Packet{};out.src=nonce?nonce:1;paired=false;}
  bool queue(const uint8_t* data, unsigned n) {
    if(!paired || out.size || n==0 || n>19)return false;
    memcpy(out.bytes,data,n);out.size=n;return true;
  }
  template<class Write>
  bool receive(const Packet& p,Write writeBytes) {
    if(!p.src || p.size>19 || (p.dst && p.dst!=out.src))return false;
    if(out.dst && p.src!=out.dst)return false;
    if(!p.dst && (p.size || paired))return false;
    out.dst=p.src;
    if(!p.dst)return true;
    paired=true;
    if(out.size && p.next==uint16_t(out.seq+1)) {
      out.seq++;out.size=0;memset(out.bytes,0,sizeof(out.bytes));
    }
    if(p.size && p.seq==out.next) {
      if(!writeBytes(p.bytes,p.size))return false;
      out.next++;
    }
    return true;
  }
};
