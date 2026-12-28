#include "NrfBridge/Link.h"
#include <vector>
#include <cassert>
#include <random>
#include <cstdio>
using Bytes=std::vector<uint8_t>;
int main(){
  std::mt19937 rng(503);
  for(int loss:{0,10,35}){
    Link a,b;
    a.reset(123);b.reset(456);
    Bytes ab(65536),ba(33101),gotA,gotB;
    for(auto& x:ab)x=rng();
    for(auto& x:ba)x=rng();
    unsigned ia=0,ib=0;
    auto feed=[](Link& l,Bytes& bytes,unsigned& pos){
      if(pos==bytes.size())return;
      unsigned n=std::min<unsigned>(19,bytes.size()-pos);
      if(l.queue(&bytes[pos],n))pos+=n;
    };
    auto pass=[&](Link& from,Link& to,Bytes& dest){
      Packet p=from.out;
      auto accept=[&](const uint8_t* d,uint8_t n){dest.insert(dest.end(),d,d+n);return true;};
      if(rng()%100<static_cast<unsigned>(loss))return false;
      bool ok=to.receive(p,accept);
      if(rng()%3==0)to.receive(p,accept);
      return ok;
    };
    int polls=0;
    while(polls++<50000){
      feed(a,ab,ia);
      if(pass(a,b,gotB)){feed(b,ba,ib);pass(b,a,gotA);}
      if(gotA==ba && gotB==ab && !a.out.size && !b.out.size)break;
    }
    assert(polls<50000 && gotA==ba && gotB==ab);
    printf("PASS duplex simulated loss %d%%, %d polls, byte-exact, duplicate injection\n",loss,polls);
    auto discard=[](const uint8_t*,uint8_t){return true;};
    Packet p=b.out;p.size=20;assert(!a.receive(p,discard));
    p.size=0;p.dst=100;assert(!a.receive(p,discard));
    Packet stale=b.out;a.reset(987);assert(!a.receive(stale,discard));
  }
}
