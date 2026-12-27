package cn.xulan.storage;

import com.sun.jna.Memory;
import com.sun.jna.platform.win32.*;
import java.nio.file.Path;
import static com.sun.jna.platform.win32.WinBase.*;
import static com.sun.jna.platform.win32.WinNT.*;

/** JDK 21's Windows BasicFileAttributes can omit the file key. NTFS creation time
 * can also survive replacement. Get the volume and 128-bit ID plus ChangeTime. */
record WindowsObjectId(long volume,long low,long high,long changeTime) {
    static WindowsObjectId read(Path path) {
        var kernel=Kernel32.INSTANCE;
        var handle=kernel.CreateFile(path.toAbsolutePath().toString(),FILE_READ_ATTRIBUTES,
            FILE_SHARE_READ | FILE_SHARE_DELETE,null,OPEN_EXISTING,FILE_FLAG_OPEN_REPARSE_POINT,null);
        if(INVALID_HANDLE_VALUE.equals(handle))return null;
        try(var id=new Memory(FILE_ID_INFO.sizeOf());var basic=new Memory(FILE_BASIC_INFO.sizeOf())) {
            if(!kernel.GetFileInformationByHandleEx(handle,FileIdInfo,id,new WinDef.DWORD(id.size()))
              || !kernel.GetFileInformationByHandleEx(handle,FileBasicInfo,basic,new WinDef.DWORD(basic.size())))return null;
            var times=new FILE_BASIC_INFO(basic);
            if((times.FileAttributes & FILE_ATTRIBUTE_REPARSE_POINT)!=0 || times.ChangeTime.getValue()==0)return null;
            return new WindowsObjectId(id.getLong(0),id.getLong(8),id.getLong(16),times.ChangeTime.getValue());
        } finally {kernel.CloseHandle(handle);}
    }
}
