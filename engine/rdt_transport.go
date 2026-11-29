package cs2

// Dedicated, bounded TCP-only SD probe transport. Reuses the pinned CS2 LAN
// handshake and TCP framing, not the live worker. No media or arbitrary
// command API is exposed to the app.
import (
    "context"
    "encoding/binary"
    "errors"
    "io"
    "net"
    "sync"
    "time"
)

const homeCamRDTLimit = 16 << 20

type HomeCamRDTConn struct {
    tcp *tcpConn
    writeMu sync.Mutex
    closeOnce sync.Once
    closed chan struct{}
    seq [2]uint16
    pending [2][]byte
    stats HomeCamRDTWireStats
}

// Only counts, no addresses, headers, ciphertext, timestamps or media.
type HomeCamRDTWireStats struct{Frames, RDTFrames, RDTBytes, Messages, HeaderVariants int}
func(c *HomeCamRDTConn) WireStats()HomeCamRDTWireStats{return c.stats}

func DialHomeCamRDT(host string)(*HomeCamRDTConn,error){
    ip:=net.ParseIP(host)
    if ip==nil||ip.To4()==nil||!ip.IsPrivate(){return nil,errors.New("rdt local address required")}
    raw,err:=handshake(host,"tcp")
    if err!=nil{return nil,err}
    tcp,ok:=raw.(*tcpConn)
    if !ok{_ = raw.Close();return nil,errors.New("rdt TCP required")}
    remote,ok:=tcp.RemoteAddr().(*net.TCPAddr)
    if !ok||!remote.IP.Equal(ip){_ = tcp.Close();return nil,errors.New("rdt peer mismatch")}
    c:=&HomeCamRDTConn{tcp:tcp,closed:make(chan struct{})}
    go c.keepalive()
    return c,nil
}

func(c *HomeCamRDTConn) keepalive(){
    tick:=time.NewTicker(time.Second);defer tick.Stop()
    for{select{
    case <-c.closed:return
    case <-tick.C:
        if c.write([]byte{magic,msgPing,0,0})!=nil{_ = c.Close();return}
    }}
}

func(c *HomeCamRDTConn) write(frame []byte)error{
    c.writeMu.Lock();defer c.writeMu.Unlock()
    if err:=c.tcp.SetWriteDeadline(time.Now().Add(2*time.Second));err!=nil{return err}
    _,err:=c.tcp.Write(frame)
    return err
}

func(c *HomeCamRDTConn) Close()error{
    c.closeOnce.Do(func(){close(c.closed);_ = c.tcp.Close()})
    return nil
}
// Best-effort normal session release; cancellation still closes the socket immediately.
func(c *HomeCamRDTConn) Finish(){
    _=c.write([]byte{magic,msgClose,0,0})
    _=c.Close()
}
func(c *HomeCamRDTConn) Protocol()string{return "cs2+tcp"}
func(c *HomeCamRDTConn) Version()string{return "CS2"}
func(c *HomeCamRDTConn) RemoteAddr()net.Addr{return c.tcp.RemoteAddr()}
func(c *HomeCamRDTConn) SetDeadline(t time.Time)error{return c.tcp.SetReadDeadline(t)}
func(c *HomeCamRDTConn) ReadPacket()([]byte,[]byte,error){return nil,nil,errors.New("rdt media disabled")}
func(c *HomeCamRDTConn) WritePacket([]byte,[]byte)error{return errors.New("rdt media disabled")}

func(c *HomeCamRDTConn) send(channel byte,body []byte)error{
    if channel>1||len(body)>4096{return errors.New("rdt request limit")}
    seq:=c.seq[channel];c.seq[channel]++
    frame:=make([]byte,12+len(body))
    frame[0],frame[1],frame[4],frame[5]=magic,msgDrw,magicDrw,channel
    binary.BigEndian.PutUint16(frame[2:],uint16(len(frame)-4))
    binary.BigEndian.PutUint16(frame[6:],seq)
    binary.BigEndian.PutUint32(frame[8:],uint32(len(body)))
    copy(frame[12:],body)
    return c.write(frame)
}
func(c *HomeCamRDTConn) WriteCommand(cmd uint32,data []byte)error{
    return c.send(0,append(binary.BigEndian.AppendUint32(nil,cmd),data...))
}
func(c *HomeCamRDTConn) ReadCommand()(uint32,[]byte,error){
    data,err:=c.readMessage(0)
    if err!=nil{return 0,nil,err}
    if len(data)<4{return 0,nil,errors.New("rdt short command")}
    return binary.LittleEndian.Uint32(data),data[4:],nil
}
func(c *HomeCamRDTConn) WriteRDT(body []byte)error{return c.send(1,body)}
func(c *HomeCamRDTConn) ReadRDT(ctx context.Context,until time.Time)([]byte,error){
    if err:=ctx.Err();err!=nil{return nil,err}
    if d,ok:=ctx.Deadline();ok&&d.Before(until){until=d}
    if err:=c.tcp.SetReadDeadline(until);err!=nil{return nil,err}
    return c.readMessage(1)
}

// A timeout is meaningful only between complete frames/messages. A partial
// header, payload, or length-prefixed message is a hard truncation error.
func(c *HomeCamRDTConn) readMessage(ch byte)([]byte,error){
    for{
        b:=c.pending[ch]
        if len(b)>=4{
            n:=int(binary.BigEndian.Uint32(b))
            if n<=0||n>homeCamRDTLimit{return nil,errors.New("rdt message limit")}
            if len(b)>=4+n{
                result:=b[4:4+n]
                c.pending[ch]=b[4+n:]
                if ch==1{c.stats.Messages++}
                return result,nil
            }
        }
        var h [8]byte
        got,err:=io.ReadFull(c.tcp.rd,h[:])
        if err!=nil{
            if got!=0||len(b)!=0{return nil,errors.New("rdt truncated frame")}
            return nil,err
        }
        n:=int(binary.BigEndian.Uint16(h[:]))
        if n<4{return nil,errors.New("rdt invalid TCP frame")}
        frame:=make([]byte,n)
        if _,err=io.ReadFull(c.tcp.rd,frame);err!=nil{return nil,errors.New("rdt truncated payload")}
        c.stats.Frames++
        // The pinned CS2 reader and the RDT reference both use the outer
        // TCP length, not the redundant inner length or inbound byte 2.
        // Count variants rather than rejecting a fully bounded frame.
        if h[2]!=magicTCP||int(binary.BigEndian.Uint16(frame[2:]))!=n-4{c.stats.HeaderVariants++}
        if frame[0]!=magic{return nil,errors.New("rdt invalid frame")}
        switch frame[1]{
        case msgPing:
            if err=c.write([]byte{magic,msgPong,0,0});err!=nil{return nil,err}
        case msgClose,msgCloseAck:return nil,io.EOF
        case msgDrw:
            if n<8||frame[4]!=magicDrw{return nil,errors.New("rdt invalid data")}
            channel:=frame[5]
            if channel==1{c.stats.RDTFrames++;c.stats.RDTBytes+=n-8}
            if channel>1{continue}
            // Channel 0 is only used at authentication. Drop later unsolicited
            // control responses; never expose their content to diagnostics.
            if ch==1&&channel==0{continue}
            if len(c.pending[channel])+n-8>homeCamRDTLimit+4+65535{return nil,errors.New("rdt buffer limit")}
            c.pending[channel]=append(c.pending[channel],frame[8:]...)
        }
    }
}
