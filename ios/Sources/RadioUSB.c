// SPDX-License-Identifier: MIT
// Direct connection to the stock CDC control and data interfaces.
// The OS must expose a serial callout or the IOUSBFamily user client to
// this process. Never detach a system driver or claim other USB devices.
#include "RadioUSB.h"
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <unistd.h>
#include <fcntl.h>
#include <termios.h>
#include <poll.h>
#ifndef K10_HOST_TEST
#include <CoreFoundation/CoreFoundation.h>
#include <dlfcn.h>
#include <sys/ioctl.h>
#endif

typedef struct {
    uint8_t type, request;
    uint16_t value, index, length;
    void *buffer;
    uint32_t done, idleTimeout, timeout;
} Request;

// Binary layout of IOUSBInterfaceInterface190. Keep unavailable methods
// in their ABI slots even on SDKs that do not ship IOUSBLib.h.
typedef struct {
    void *reserved, *query, *retain;
    uint32_t (*release)(void *);
    void *async[4];
    int (*open)(void *), (*close)(void *);
    int (*classCode)(void *,uint8_t *);
    void *subclass, *protocol;
    int (*vendor)(void *,uint16_t *), (*product)(void *,uint16_t *);
    void *deviceRelease, *configuration;
    int (*number)(void *,uint8_t *);
    void *alternate;
    int (*endpoints)(void *,uint8_t *);
    int (*location)(void *,uint32_t *);
    void *device, *setAlternate, *busFrame, *control, *controlAsync;
    int (*pipe)(void *,uint8_t,uint8_t *,uint8_t *,uint8_t *,uint16_t *,uint8_t *);
    void *pipeOperations[10];
    int (*request)(void *,uint8_t,Request *);
    void *requestAsync;
    int (*read)(void *,uint8_t,void *,uint32_t *,uint32_t,uint32_t);
    int (*write)(void *,uint8_t,void *,uint32_t,uint32_t,uint32_t);
} USBMethods;
typedef USBMethods **Interface;
_Static_assert(offsetof(USBMethods,read)==39*sizeof(void *),"IOUSBInterfaceInterface190 layout");
struct K10Port {
    int fd;
    void *library;
    Interface control, data;
    uint8_t in, out, number;
    unsigned opened;
};

void k10_close(K10Port *p) {
    if (!p) return;
    if (p->fd>=0) close(p->fd);
    if (p->opened>=2) (*p->data)->close(p->data);
    if (p->opened>=1) (*p->control)->close(p->control);
    if (p->data) (*p->data)->release(p->data);
    if (p->control) (*p->control)->release(p->control);
#ifndef K10_HOST_TEST
    if (p->library) dlclose(p->library);
#endif
    free(p);
}

static int activate(K10Port *p) {
    Interface d=p->data,c=p->control;
    if (!d || !c) return -2;
    if ((*c)->open(c)) return -3;
    p->opened=1;
    if ((*d)->open(d)) return -3;
    p->opened=2;
    uint8_t count=0;
    if ((*c)->number(c,&p->number) || (*d)->endpoints(d,&count) || count>32) return -4;
    for (uint8_t i=1;i<=count;i++) {
        uint8_t dir,ep,type,interval;
        uint16_t packet;
        if ((*d)->pipe(d,i,&dir,&ep,&type,&packet,&interval) || type!=2 || packet!=64) continue;
        if (dir==1 && ep==1) p->in=i;
        if (dir==0 && ep==2) p->out=i;
    }
    if (!p->in || !p->out) return -4;
    uint8_t coding[]={0,0x96,0,0,0,0,8};
    Request line={0x21,0x20,0,p->number,7,coding,0,500,500};
    Request dtr={0x21,0x22,1,p->number,0,NULL,0,500,500};
    // Fixed-speed revisions may ignore these. HELLO verifies the link.
    (*c)->request(c,0,&line);
    (*c)->request(c,0,&dtr);
    return 0;
}

int k10_read(K10Port *p,uint8_t *bytes) {
    if (p->fd>=0) {
        struct pollfd pollfd={p->fd,POLLIN,0};
        int ret=poll(&pollfd,1,24);
        if (!ret || (ret<0 && errno==EINTR)) return 0;
        if (ret<0 || !(pollfd.revents&POLLIN)) return -1;
        ssize_t n=read(p->fd,bytes,64);
        return n>0?(int)n:(n<0 && (errno==EAGAIN || errno==EINTR)?0:-1);
    }
    uint32_t count=64;
    uint32_t result=(*p->data)->read(p->data,p->in,bytes,&count,24,48);
    if (result==0xe00002d6u || result==0xe0004051u) return 0;
    return result || count>64 ? -1 : (int)count;
}

int k10_write(K10Port *p,const uint8_t *bytes,int count) {
    if (count<1 || count>64) return -1;
    if (p->fd>=0) {
        struct pollfd w={p->fd,POLLOUT,0};
        if (poll(&w,1,900)<=0 || !(w.revents&POLLOUT)) return -1;
        return write(p->fd,bytes,count)==count ? 0:-1;
    }
    return (*p->data)->write(p->data,p->out,(void *)bytes,count,900,900);
}

#ifndef K10_HOST_TEST
typedef struct {
    void *reserved;
    int (*query)(void *, CFUUIDBytes, void **);
    void *retain;
    uint32_t (*release)(void *);
} Plugin;
typedef uint32_t Service;
typedef struct {
    CFMutableDictionaryRef (*match)(const char *);
    int (*services)(uint32_t,CFDictionaryRef,Service *);
    Service (*next)(Service);
    int (*release)(Service);
    int (*plugin)(Service,CFUUIDRef,CFUUIDRef,Plugin ***,int32_t *);
    CFTypeRef (*property)(Service,const char *,CFStringRef,CFAllocatorRef,uint32_t);
} Registry;

static int number(Registry *io,Service device,CFStringRef name) {
    CFTypeRef value=io->property(device,"IOService",name,NULL,3);
    int result=-1;
    if (value && CFGetTypeID(value)==CFNumberGetTypeID())
        CFNumberGetValue(value,kCFNumberIntType,&result);
    if (value) CFRelease(value);
    return result;
}

static int serial(Registry *io,Service device) {
    CFTypeRef value=io->property(device,"IOService",CFSTR("IOCalloutDevice"),NULL,0);
    if (!value) return -1;
    char path[256];
    int valid=CFGetTypeID(value)==CFStringGetTypeID() &&
        CFStringGetCString(value,path,sizeof(path),kCFStringEncodingUTF8);
    CFRelease(value);
    if (!valid || strncmp(path,"/dev/cu.",8) || strchr(path+8,'/')) return -1;
    int fd=open(path,O_RDWR|O_NOCTTY|O_NONBLOCK);
    if (fd<0) return -1;
    struct termios cfg;
    if (!tcgetattr(fd,&cfg)) {
        cfmakeraw(&cfg);
        cfg.c_cflag=CS8|CLOCAL|CREAD;
        cfsetspeed(&cfg,B38400);
        if (!tcsetattr(fd,TCSANOW,&cfg)) {
            int lines=TIOCM_DTR;
            ioctl(fd,TIOCMBIS,&lines);
            return fd;
        }
    }
    close(fd);
    return -1;
}

K10Port *k10_open(int32_t *error) {
    *error=-1;
    // iOS SDKs differ in which IOKit services they expose. Resolve only
    // documented registry and plug-in calls, and fail closed if unavailable.
    void *lib=dlopen("/System/Library/Frameworks/IOKit.framework/IOKit",RTLD_NOW|RTLD_LOCAL);
    if (!lib) return NULL;
    Registry io={
        dlsym(lib,"IOServiceMatching"),dlsym(lib,"IOServiceGetMatchingServices"),
        dlsym(lib,"IOIteratorNext"),dlsym(lib,"IOObjectRelease"),
        dlsym(lib,"IOCreatePlugInInterfaceForService"),dlsym(lib,"IORegistryEntrySearchCFProperty")
    };
    if (!io.match || !io.services || !io.next || !io.release || !io.property) { dlclose(lib);return NULL; }
    K10Port *p=calloc(1,sizeof(*p));
    if (!p) { dlclose(lib);return NULL; }
    p->fd=-1;
    uint32_t location=0;
    const char *classes[]={"IOSerialBSDClient","IOUSBHostInterface","IOUSBInterface"};
    CFUUIDRef user=CFUUIDCreateFromString(NULL,CFSTR("2D9786C6-9EF3-11D4-AD51-000A27052861"));
    CFUUIDRef kind=CFUUIDCreateFromString(NULL,CFSTR("C244E858-109C-11D4-91D4-0050E4C6426F"));
    CFUUIDRef api=CFUUIDCreateFromString(NULL,CFSTR("8FDB8455-74A6-11D6-97B1-003065D3608E"));
    *error=-2;
    for (int i=0;i<3 && p->fd<0 && !(p->control && p->data);i++) {
        Service iter=0,svc;
        CFMutableDictionaryRef filter=io.match(classes[i]);
        if (!filter || io.services(0,filter,&iter)) { *error=-3;continue; }
        while ((svc=io.next(iter))) {
            int match=number(&io,svc,CFSTR("idVendor"))==0x36b7 &&
                      number(&io,svc,CFSTR("idProduct"))==1;
            if (!match) { io.release(svc); continue; }
            *error=-3;
            if (!i) {
                p->fd=serial(&io,svc);io.release(svc);
                if (p->fd>=0) break;
                continue;
            }
            Plugin **plugin=NULL;
            int32_t score;
            int result=io.plugin?io.plugin(svc,user,kind,&plugin,&score):-1;
            io.release(svc);
            if (result || !plugin) continue;
            Interface iface=NULL;
            result=(*plugin)->query(plugin,CFUUIDGetUUIDBytes(api),(void **)&iface);
            (*plugin)->release(plugin);
            if (result || !iface) continue;
            uint8_t cls;
            uint32_t here;
            uint16_t vid,pid;
            if (!(*iface)->classCode(iface,&cls) && !(*iface)->location(iface,&here) &&
                !(*iface)->vendor(iface,&vid) && !(*iface)->product(iface,&pid) &&
                vid==0x36b7 && pid==1 && ((!p->control && !p->data) || location==here)) {
                if (cls==2 && !p->control) { location=here;p->control=iface;iface=NULL; }
                if (cls==10 && !p->data) { location=here;p->data=iface;iface=NULL; }
            }
            if (iface) (*iface)->release(iface);
            if (p->control && p->data) break;
        }
        io.release(iter);
    }
    CFRelease(user);CFRelease(kind);CFRelease(api);
    if (p->fd>=0) *error=0;
    else if (p->control && p->data) *error=activate(p);
    if (*error) { k10_close(p); dlclose(lib); return NULL; }
    // The COM interface owns code in the framework until close.
    p->library=lib;
    return p;
}
#endif
