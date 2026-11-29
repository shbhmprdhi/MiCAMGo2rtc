package main

import (
    "bytes"
    "encoding/binary"
    "errors"
    "io"
    "net"
    "os"
    "time"
    "github.com/AlexxIT/go2rtc/internal/app"
)

const maxConfig = 1024 * 1024

// A dedicated private filesystem socket carries initial YAML and durable-write
// acknowledgements. No credentials in argv, environment, stdout, or disk.
func openHomeCamConfig() (net.Conn, error) {
    path := os.Getenv("HOMECAM_VAULT_SOCKET")
    if path == "" { return nil, errors.New("missing private vault socket") }
    ln, err := net.ListenUnix("unix", &net.UnixAddr{Name:path,Net:"unix"})
    if err != nil {return nil,err}
    defer ln.Close()
    if err=os.Chmod(path,0600);err!=nil{return nil,err}
    _=ln.SetDeadline(time.Now().Add(15*time.Second))
    conn,err:=ln.AcceptUnix()
    if err!=nil{return nil,err}
    _=conn.SetDeadline(time.Now().Add(15*time.Second))
    data,err:=readConfigFrame(conn)
    if err==nil {err=app.InitHomeCamConfig(data,func(next []byte)error{
        _=conn.SetDeadline(time.Now().Add(15*time.Second))
        if err:=writeConfigFrame(conn,next);err!=nil{return err}
        var ack [1]byte
        if _,err:=io.ReadFull(conn,ack[:]);err!=nil{return err}
        if ack[0]!=1{return errors.New("vault rejected write")}
        return conn.SetDeadline(time.Time{})
    })}
    if err!=nil{conn.Close();return nil,err}
    if _,err=conn.Write([]byte{1});err!=nil{conn.Close();return nil,err}
    _=conn.SetDeadline(time.Time{})
    return conn,nil
}

func readConfigFrame(r io.Reader)([]byte,error){
    var n uint32
    if err:=binary.Read(r,binary.BigEndian,&n);err!=nil{return nil,err}
    if n>maxConfig{return nil,errors.New("configuration too large")}
    data:=make([]byte,n)
    _,err:=io.ReadFull(r,data)
    return data,err
}
func writeConfigFrame(w io.Writer,b []byte)error{
    if len(b)>maxConfig{return errors.New("configuration too large")}
    if err:=binary.Write(w,binary.BigEndian,uint32(len(b)));err!=nil{return err}
    _,err:=io.Copy(w,bytes.NewReader(b))
    return err
}
