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
