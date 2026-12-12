import { LucideFolderUp, LucideLoaderCircle, LucideRotateCcw, LucideUpload, LucideX } from '@lucide/angular';
import { Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { ChapterImportSession } from '../data-access/chapter-import-session.js';
import type { PickedFile, UploadEntry } from '../data-access/chapter-import-session.js';

/** The relative path a picked file is uploaded under: its path inside the chosen folder, or its name. */
export function relativePath(file: File): string {
  const relative = (file as File & { webkitRelativePath?: string }).webkitRelativePath;

  return relative && relative.length > 0 ? relative : file.name;
}

/** The upload step: CBZ or ZIP files and folders of images, each file with its progress and a way to stop it. */
@Component({
  selector: 'app-import-upload',
  imports: [LucideFolderUp, LucideLoaderCircle, LucideRotateCcw, LucideUpload, LucideX, TranslatePipe, ButtonModule, UiBytes, UiNumber],
  templateUrl: './import-upload.html',
  styleUrl: './import-upload.scss',
})
export class ImportUpload {
  protected readonly imports = inject(ChapterImportSession);
  protected readonly limits = this.imports.limits;
  protected readonly finished = computed(() => this.imports.uploads().filter((entry) => entry.state === 'done').length);
  protected readonly ready = computed(() => (this.imports.uploadSession()?.uploadedFiles ?? 0) > 0 && !this.imports.uploading());

  protected pick(event: Event) {
    const input = event.target as HTMLInputElement;
    const picked: PickedFile[] = Array.from(input.files ?? [], (file) => ({ path: relativePath(file), file }));

    this.imports.add(picked);
    // The same files can be chosen again after a cancellation.
    input.value = '';
  }

  protected percent(entry: UploadEntry): number {
    return entry.size > 0 ? Math.min(100, Math.round((entry.loaded / entry.size) * 100)) : entry.state === 'done' ? 100 : 0;
  }
}
