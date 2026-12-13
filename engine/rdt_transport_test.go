package cs2
import("bufio";"context";"errors";"io";"encoding/binary";"net";"testing";"time")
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

func TestHomeCamRDTHandshakeCancellation(t *testing.T){
    listener,err:=net.ListenUDP("udp4",&net.UDPAddr{IP:net.IPv4(127,0,0,1)})
    if err!=nil{t.Fatal(err)}
    defer listener.Close()
    ctx,cancel:=context.WithCancel(context.Background())
    defer cancel()
    done:=make(chan error,1)
    go func(){conn,err:=homeCamRDTH2TCP(ctx,listener.LocalAddr().(*net.UDPAddr));if conn!=nil{conn.Close()};done<-err}()
    _=listener.SetReadDeadline(time.Now().Add(time.Second))
    b:=make([]byte,1200)
    n,_,err:=listener.ReadFromUDP(b)
    if err!=nil||n!=4||b[1]!=msgLanSearch{t.Fatal("missing search",err)}
    cancel()
    select{
    case err:=<-done:if !errors.Is(err,context.Canceled){t.Fatal("wrong cancel",err)}
    case <-time.After(time.Second):t.Fatal("handshake survived cancel")
    }
}
func TestHomeCamRDTHandshakeAndTeardown(t *testing.T){
    tcp,err:=net.ListenTCP("tcp4",&net.TCPAddr{IP:net.IPv4(127,0,0,1)})
    if err!=nil{t.Fatal(err)}
    defer tcp.Close()
    udp,err:=net.ListenUDP("udp4",&net.UDPAddr{IP:net.IPv4(127,0,0,1),Port:tcp.Addr().(*net.TCPAddr).Port})
    if err!=nil{t.Fatal(err)}
    defer udp.Close()
    ctx,cancel:=context.WithTimeout(context.Background(),3*time.Second)
    defer cancel()
    result:=make(chan *tcpConn,1)
    go func(){c,_:=homeCamRDTH2TCP(ctx,udp.LocalAddr().(*net.UDPAddr));result<-c}()
    _=udp.SetReadDeadline(time.Now().Add(time.Second))
    b:=make([]byte,1200)
    n,peer,err:=udp.ReadFromUDP(b)
    if err!=nil||n!=4||b[1]!=msgLanSearch{t.Fatal("search",err)}
    reply:=make([]byte,16);reply[0]=magic;reply[1]=msgPunchPkt
    if _,err=udp.WriteToUDP(reply,peer);err!=nil{t.Fatal(err)}
    n,peer,err=udp.ReadFromUDP(b)
    if err!=nil||n!=16||b[1]!=msgPunchPkt{t.Fatal("punch",err)}
    reply[1]=msgP2PRdyTCP
    if _,err=udp.WriteToUDP(reply,peer);err!=nil{t.Fatal(err)}
    _=tcp.SetDeadline(time.Now().Add(time.Second))
    remote,err:=tcp.AcceptTCP()
    if err!=nil{t.Fatal(err)}
    defer remote.Close()
    var raw *tcpConn
    select{case raw=<-result:case <-ctx.Done():t.Fatal("no TCP handoff")}
    if raw==nil{t.Fatal("nil TCP")}
    c:=&HomeCamRDTConn{tcp:raw,closed:make(chan struct{}),workerDone:make(chan struct{}),ctx:ctx}
    c.cancelStop=context.AfterFunc(ctx,func(){_ = c.Close()})
    go c.keepalive()
    readDone:=make(chan error,1)
    go func(){_,err:=c.ReadRDT(ctx,time.Now().Add(time.Minute));readDone<-err}()
    cancel()
    select{case err:=<-readDone:if err==nil{t.Fatal("read succeeded after cancel")};case <-time.After(time.Second):t.Fatal("read not interrupted")}
    c.Finish()
    select{case <-c.workerDone:default:t.Fatal("keepalive still active")}
    _=remote.SetReadDeadline(time.Now().Add(time.Second))
    if _,err=remote.Read(b);!errors.Is(err,io.EOF){t.Fatal("socket not closed",err)}
}
