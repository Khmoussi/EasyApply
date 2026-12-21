package com.example.EasyApply.sources.data;

import com.example.EasyApply.Data.CompanyDetailsRequest;

import java.util.List;

/**
 * Paginated LinkedIn job search result. Each row includes job metadata plus
 * enriched company website (same shape as company search for scrape reuse).
 */
public class JobSearchResponse {
    private List<CompanyDetailsRequest> jobs;
    private int page;
    private int totalPages;
    private boolean hasMore;

    public JobSearchResponse() {
    }

    public JobSearchResponse(List<CompanyDetailsRequest> jobs, int page, int totalPages, boolean hasMore) {
        this.jobs = jobs;
        this.page = page;
        this.totalPages = totalPages;
        this.hasMore = hasMore;
    }

    public static JobSearchResponse of(List<CompanyDetailsRequest> jobs, int page, int totalPages) {
        boolean hasMore = totalPages > 0 ? page < totalPages : !jobs.isEmpty();
        return new JobSearchResponse(jobs, page, totalPages, hasMore);
    }

    public List<CompanyDetailsRequest> getJobs() {
        return jobs;
    }

    public void setJobs(List<CompanyDetailsRequest> jobs) {
        this.jobs = jobs;
    }

    public int getPage() {
        return page;
    }

    public void setPage(int page) {
        this.page = page;
    }

    public int getTotalPages() {
        return totalPages;
    }

    public void setTotalPages(int totalPages) {
        this.totalPages = totalPages;
    }

    public boolean isHasMore() {
        return hasMore;
    }

    public void setHasMore(boolean hasMore) {
        this.hasMore = hasMore;
    }
}
