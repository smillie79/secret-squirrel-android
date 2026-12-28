// Experimental ESP32-S3 USB-powered bench bridge. RF24 1.4.x + Arduino ESP32 3.x.
// Set the role and an authorised test channel on BOTH nodes before enabling.
#include <WiFi.h>
#include <SPI.h>
#include <RF24.h>
#include "Link.h"
constexpr bool enabled=false;
constexpr bool nodeA=true;
constexpr int rfChannel=-1;
constexpr uint8_t ce=9, csn=10, sck=12, miso=13, mosi=11;
const uint8_t pipes[2][6]={"Sq4a1","Sq4b2"};
RF24 radio(ce,csn);
WiFiServer server(42744);
WiFiClient phone;
Link linkState;
uint32_t lastRx,lastPoll;
bool waiting;
void setup(){
  Serial.begin(115200);
  if(!enabled || rfChannel<2 || rfChannel>80){
    for(;;){Serial.println("Radio disabled. Configure lab role and frequency first.");delay(3000);}
  }
  SPI.begin(sck,miso,mosi,csn);
  if(!radio.begin()){Serial.println("Check radio power and SPI");for(;;)delay(1000);}
  radio.setPALevel(RF24_PA_MIN);
  radio.setChannel(rfChannel);
  radio.setDataRate(RF24_1MBPS);
  radio.setAutoAck(false);
  radio.setCRCLength(RF24_CRC_16);
  radio.setPayloadSize(sizeof(Packet));
  radio.openWritingPipe(pipes[nodeA?1:0]);
  radio.openReadingPipe(1,pipes[nodeA?0:1]);
  radio.startListening();
  WiFi.mode(WIFI_AP);
  IPAddress ip(192,168,84,1);
  char pw[25];
  snprintf(pw,sizeof(pw),"%08lx%08lx%08lx",(unsigned long)esp_random(),(unsigned long)esp_random(),(unsigned long)esp_random());
  if(!WiFi.softAPConfig(ip,ip,IPAddress(255,255,255,0)) ||
     !WiFi.softAP(nodeA?"Squirrel-04-A":"Squirrel-04-B",pw,nodeA?1:6,0,1)){
    Serial.println("AP failed");for(;;)delay(1000);
  }
  Serial.printf("Temporary lab Wi-Fi password: %s\n",pw);
  server.begin();
}
void sendFrame(){
  if(linkState.paired && !linkState.out.size && phone.available()>0){
    uint8_t data[19];
    int n=phone.read(data,sizeof(data));
    if(n>0)linkState.queue(data,n);
  }
  radio.stopListening();
  radio.write(&linkState.out,sizeof(Packet));
  radio.startListening();
  lastPoll=micros();waiting=true;
}
void loop(){
  if(!phone.connected()){
    phone.stop();
    phone=server.accept();
    if(!phone){delay(4);return;}
    phone.setNoDelay(true);
    radio.flush_rx();
    linkState.reset(esp_random());lastRx=millis();lastPoll=micros();waiting=false;
  }
  if(millis()-lastRx> (linkState.paired?6000u:26000u)){phone.stop();return;}
  if(radio.available()){
    Packet p;
    radio.read(&p,sizeof p);
    if(linkState.receive(p,[](const uint8_t* b,uint8_t n){
        if(phone.write(b,n)==n)return true;
        phone.stop();return false;
    })){
      lastRx=millis();waiting=false;
      if(!nodeA){delayMicroseconds(320);sendFrame();}
    }
  }
  if(nodeA && micros()-lastPoll> (waiting?7000u:(linkState.out.size || phone.available() || !linkState.paired ? 1100u : 3500u)))sendFrame();
  yield();
}
