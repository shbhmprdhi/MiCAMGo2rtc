package app

import (
    "bytes"
    "errors"
    "testing"
    "encoding/binary"
    "strings"
    "testing/iotest"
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

func TestHomeCamRAMConfigSessionPersistence(t *testing.T) {
    defer func(){homecamPersist=nil;homecamConfig=nil}()
    var saved []byte
    if err:=InitHomeCamConfig([]byte("# HomeCam\n"),func(b []byte)error{saved=append([]byte(nil),b...);return nil});err!=nil{t.Fatal(err)}
    id:="0123456789abcdef0123456789abcdef"
    if err:=SaveHomeCamSession(id,map[string]any{"source":"synthetic-session","expires":123});err!=nil{t.Fatal(err)}
    if !bytes.Contains(saved,[]byte("synthetic-session")){t.Fatal("session not acknowledged")}
    if err:=InitHomeCamConfig(saved,func([]byte)error{return nil});err!=nil{t.Fatal("saved session config rejected")}
    if err:=PatchConfig([]string{"homecam_sessions",id},"injected");err==nil{t.Fatal("generic write allowed")}
}

// Run under the existing TestHomeCamRAMConfig CI filter.
func TestHomeCamRAMConfigBootstrap(t *testing.T) {
    ticket := strings.Repeat("ab01", 16)
    yaml := []byte("xiaomi: {}\n")
    frame := func(magic, token string, size uint32, payload []byte) []byte {
        var b bytes.Buffer
        b.WriteString(magic)
        b.WriteString(token)
        if err := binary.Write(&b, binary.BigEndian, size); err != nil { t.Fatal(err) }
        b.Write(payload)
        return b.Bytes()
    }
    valid := frame("HCV2", ticket, uint32(len(yaml)), yaml)
    r := bytes.NewReader(append(append([]byte(nil), valid...), 1))
    got, data, err := ReadHomeCamBootstrap(iotest.OneByteReader(r))
    if err != nil || got != ticket || !bytes.Equal(data, yaml) || r.Len() != 1 {
        t.Fatal("bootstrap did not preserve frame boundaries")
    }
    got, data, err = ReadHomeCamBootstrap(bytes.NewReader(frame("HCV2", ticket, 0, nil)))
    if err != nil || got != ticket || len(data) != 0 { t.Fatal("empty configuration frame rejected") }
    bad := [][]byte{
        nil, valid[:3], valid[:67], valid[:70], valid[:len(valid)-1],
        frame("HCV1", ticket, uint32(len(yaml)), yaml),
        frame("HCV2", strings.Repeat("A", 64), uint32(len(yaml)), yaml),
        frame("HCV2", strings.Repeat("g", 64), uint32(len(yaml)), yaml),
        frame("HCV2", ticket, HomeCamMaxConfig+1, nil),
    }
    for i, b := range bad {
        got, data, err := ReadHomeCamBootstrap(bytes.NewReader(b))
        if err == nil || got != "" || data != nil {
            t.Fatalf("malformed bootstrap %d accepted or returned partial secrets", i)
        }
    }
}
