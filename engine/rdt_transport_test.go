package cs2
import("bufio";"encoding/binary";"net";"testing";"time")
func TestHomeCamRDTFrame(t *testing.T){
    listener,e:=net.ListenTCP("tcp4",&net.TCPAddr{IP:net.IPv4(127,0,0,1)})
    if e!=nil{t.Fatal(e)};defer listener.Close()
    writer,e:=net.DialTCP("tcp4",nil,listener.Addr().(*net.TCPAddr))
    if e!=nil{t.Fatal(e)};defer writer.Close()
    reader,e:=listener.AcceptTCP();if e!=nil{t.Fatal(e)};defer reader.Close()
    c:=&HomeCamRDTConn{tcp:&tcpConn{reader,bufio.NewReader(reader)},closed:make(chan struct{})}
    _=reader.SetReadDeadline(time.Now().Add(time.Second))
    packet:=func(body []byte)[]byte{
        f:=[]byte{magic,msgDrw,0,0,magicDrw,1,0,0}
        f=append(f,body...);binary.BigEndian.PutUint16(f[2:],uint16(len(f)-4))
        h:=make([]byte,8);binary.BigEndian.PutUint16(h,uint16(len(f)));h[2]=magicTCP
        return append(h,f...)
    }
    b:=binary.BigEndian.AppendUint32(nil,5);b=append(b,1,2,3,4,5)
    first:=packet(b[:6])
    // Incoming redundant header fields differ on some firmware. The outer
    // bounded size still frames the complete encrypted chunk.
    first[2]=0
    binary.BigEndian.PutUint16(first[10:],0)
    if _,e=writer.Write(append(first,packet(b[6:])...));e!=nil{t.Fatal(e)}
    got,e:=c.readMessage(1);if e!=nil||len(got)!=5||got[4]!=5{t.Fatal("fragmented message",e)}
    s:=c.WireStats()
    if s.Frames!=2||s.RDTFrames!=2||s.RDTBytes!=9||s.Messages!=1||s.HeaderVariants!=1{t.Fatal("unexpected wire counters",s)}
    if _,e=writer.Write(packet(binary.BigEndian.AppendUint32(nil,homeCamRDTLimit+1)));e!=nil{t.Fatal(e)}
    if _,e=c.readMessage(1);e==nil{t.Fatal("oversize accepted")}
}
