package app

import (
    "bytes"
    "errors"
    "testing"
)

func TestHomeCamRAMConfig(t *testing.T) {
    defer func(){homecamPersist=nil;homecamConfig=nil}()
    var saved []byte
    fail := false
    if err := InitHomeCamConfig([]byte("xiaomi:\n  account: old\n"),func(b []byte) error{
        if fail {return errors.New("write failed")}
        saved=append([]byte(nil),b...);return nil
    });err!=nil{t.Fatal(err)}
    if err:=PatchConfig([]string{"xiaomi","account"},"new");err!=nil{t.Fatal(err)}
    if !bytes.Contains(saved,[]byte("new")){t.Fatal("not persisted")}
    fail=true
    if err:=PatchConfig([]string{"xiaomi","account"},"bad");err==nil{t.Fatal("write failure ignored")}
    if !bytes.Equal(homecamConfig,saved){t.Fatal("unacknowledged change retained")}
    if err:=PatchConfig([]string{"api","listen"},":1984");err==nil{t.Fatal("listener override accepted")}
    if err:=InitHomeCamConfig([]byte("api: {}"),func([]byte)error{return nil});err==nil{t.Fatal("unsafe startup config accepted")}
}

func TestHomeCamRAMConfigCameraRegistry(t *testing.T) {
    defer func(){homecamPersist=nil;homecamConfig=nil}()
    var saved []byte
    writes:=0
    fail:=false
    if err:=InitHomeCamConfig([]byte("# HomeCam\n"),func(b []byte)error{
        if fail{return errors.New("write failed")};saved=append([]byte(nil),b...);writes++;return nil
    });err!=nil{t.Fatal(err)}
    a:="0123456789abcdef0123456789abcdef"
    b:="fedcba9876543210fedcba9876543210"
    if err:=SaveHomeCamCamera(a,"Front","xiaomi://a","xiaomi://b");err!=nil{t.Fatal(err)}
    if err:=SaveHomeCamCamera(b,"Back","xiaomi://c","xiaomi://d");err!=nil{t.Fatal(err)}
    if writes!=2{t.Fatal("expected one durable write per camera")}
    for _,name:=range []string{"hc_"+a+"_hd","hc_"+a+"_sd","hc_"+b+"_hd","hc_"+b+"_sd","Front","Back"}{
        if !bytes.Contains(saved,[]byte(name)){t.Fatal("camera registration lost")}
    }
    fail=true
    if err:=SaveHomeCamCamera(a,"Changed","xiaomi://e","xiaomi://f");err==nil{t.Fatal("write failure ignored")}
    if !bytes.Equal(saved,homecamConfig){t.Fatal("uncommitted state retained")}
}
