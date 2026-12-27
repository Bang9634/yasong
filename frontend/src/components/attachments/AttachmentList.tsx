import { FileText, Download } from 'lucide-react';
import { downloadFile, formatFileSize } from '@/utils/fileUtils';
import { getFullImageUrl } from '@/utils/api';

export interface Attachment {
  id: number;
  fileName: string;
  fileUrl?: string;
  downloadUrl: string;
  fileSize: number;
  contentType: string;
  uploadedAt?: string;
}

interface AttachmentListProps {
  attachments: Attachment[];
  title?: string;
  theme?: 'light' | 'dark';
  /**
   * 로그인 토큰을 함께 보내 내려받는다.
   * 관리자가 숨김/임시 저장 게시글의 첨부파일을 내려받을 때 필요하다.
   */
  authenticated?: boolean;
}

export function AttachmentList({
  attachments,
  title = '첨부파일',
  theme = 'light',
  authenticated = false,
}: AttachmentListProps) {
  if (!attachments || attachments.length === 0) {
    return null;
  }

  const themeClasses = theme === 'dark' 
    ? {
        container: 'border-white/20',
        titleText: 'text-white',
        itemBg: 'bg-white/5 hover:bg-white/10 border-white/10',
        iconColor: 'text-white/60',
        fileNameText: 'text-white',
        fileSizeText: 'text-white/50',
        downloadIconHover: 'group-hover:text-white',
      }
    : {
        container: 'border-[#2C2C2C]/20',
        titleText: 'text-[#2C2C2C]',
        itemBg: 'bg-[#2C2C2C]/5 hover:bg-[#2C2C2C]/10 border-[#2C2C2C]/10',
        iconColor: 'text-[#2C2C2C]/60',
        fileNameText: 'text-[#2C2C2C]',
        fileSizeText: 'text-[#2C2C2C]/50',
        downloadIconHover: 'group-hover:text-[#C84630]',
      };

  return (
    <div className={`border-t ${themeClasses.container} pt-6`}>
      <h3 className={`text-xl font-bold ${themeClasses.titleText} mb-4 flex items-center`}>
        <FileText className="w-5 h-5 mr-2" />
        {title} ({attachments.length})
      </h3>
      <div className="space-y-2">
        {attachments.map((attachment) => {
          const itemClassName = `w-full flex items-center justify-between p-3 ${themeClasses.itemBg} border rounded-lg transition-colors group cursor-pointer`;
          const content = (
            <>
              <div className="flex items-center gap-3 flex-1 min-w-0">
                <FileText className={`w-5 h-5 ${themeClasses.iconColor} flex-shrink-0`} />
                <div className="flex-1 min-w-0 text-left">
                  <p className={`text-sm font-medium ${themeClasses.fileNameText} truncate`}>
                    {attachment.fileName}
                  </p>
                  <p className={`text-xs ${themeClasses.fileSizeText}`}>
                    {formatFileSize(attachment.fileSize)}
                  </p>
                </div>
              </div>
              <Download
                aria-hidden="true"
                className={`w-5 h-5 ${themeClasses.iconColor} ${themeClasses.downloadIconHover} flex-shrink-0 transition-colors`}
              />
            </>
          );

          // 인증 다운로드는 토큰 헤더가 필요하므로 새 탭 등으로 열 수 있는 링크 대신 버튼으로 둔다.
          if (authenticated) {
            return (
              <button
                key={attachment.id}
                type="button"
                aria-label={`${attachment.fileName} 다운로드`}
                onClick={() => {
                  downloadFile(getFullImageUrl(attachment.downloadUrl), attachment.fileName, { withAuth: true })
                    .catch(() => alert('첨부파일을 내려받지 못했습니다.'));
                }}
                className={itemClassName}
              >
                {content}
              </button>
            );
          }

          return (
            <a
              key={attachment.id}
              href={getFullImageUrl(attachment.downloadUrl)}
              download={attachment.fileName}
              className={itemClassName}
            >
              {content}
            </a>
          );
        })}
      </div>
    </div>
  );
}
