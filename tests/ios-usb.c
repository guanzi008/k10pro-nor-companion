/* SPDX-License-Identifier: MIT */
#define K10_HOST_TEST
#include "../ios/Sources/RadioUSB.c"
#include <assert.h>
#include <stdio.h>
static int closed, released, writes, reads, setup, bad;
static int openOK(void *p){return 0;}
static int shut(void *p){closed++;return 0;}
static uint32_t drop(void *p){return ++released;}
static int ctl(void *p, uint8_t *n){*n=0;return 0;}
static int count(void *p,uint8_t *n){*n=2;return 0;}
static int prop(void *p,uint8_t i,uint8_t *dir,uint8_t *ep,uint8_t *type,uint16_t *size,uint8_t *interval){
    *type=2;*size=bad?32:64;*ep=i;*dir=i==1;return 0;
}
static int request(void *p,uint8_t pipe,Request *r){
    assert(!pipe && r->type==0x21 && !r->index);
    if (!setup++) {assert(r->request==0x20 && r->length==7 && !memcmp(r->buffer,(uint8_t[]){0,150,0,0,0,0,8},7));}
    else assert(r->request==0x22 && r->value==1);
    return 0;
}
static int fetch(void *p,uint8_t i,void *dst,uint32_t *n,uint32_t t1,uint32_t t2){
    assert(i==1 && *n==64 && t1>0 && t2>=t1);
    if(!reads++) return 0xe0004051;
    *n=3;memcpy(dst,"K10",3);return 0;
}
static int sendPacket(void *p,uint8_t i,void *src,uint32_t n,uint32_t t1,uint32_t t2){
    assert(i==2 && n==3 && !memcmp(src,"K10",3));writes++;return 0;
}
int main(void){
    USBMethods m={.release=drop,.open=openOK,.close=shut,.number=ctl,.endpoints=count,.pipe=prop,.request=request,.read=fetch,.write=sendPacket};
    USBMethods *table=&m;
    for (bad=0;bad<=1;bad++){
        K10Port *p=calloc(1,sizeof(*p));p->fd=-1;p->control=p->data=&table;
        assert(activate(p)==(bad?-4:0));
        if(!bad){
            uint8_t packet[64];assert(k10_read(p,packet)==0);assert(k10_read(p,packet)==3);
            assert(k10_write(p,packet,3)==0);assert(k10_write(p,packet,65)!=0);
        }
        k10_close(p);
    }
    assert(closed==4 && released==4 && writes==1 && setup==2 && reads==2);
    puts("USB CDC interface selection, 38400 8N1, timeouts, bulk I/O, rejects bad endpoints, cleanup OK");
}
